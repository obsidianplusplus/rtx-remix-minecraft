/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.VanillaSectionBuilds;
import com.nvidia.rtxremix.minecraft.terrain.SkippedSectionRebuilds;
import com.nvidia.rtxremix.minecraft.terrain.ServerLightSnapshot;
import com.nvidia.rtxremix.minecraft.terrain.LightStorageSnapshotAccess;
import com.nvidia.rtxremix.minecraft.terrain.ClientLightSnapshotPolicy;
import com.nvidia.rtxremix.minecraft.terrain.ClientLightSnapshotPolicy.Decision;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightSectionStorage;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 客户端光照只在渲染线程访问，直接发布当前区段表。集成服务端存在跨线程读取，因此单独发布不可变快照。 */
@Mixin(LayerLightSectionStorage.class)
public abstract class LightStorageMixin<M extends DataLayerStorageMap<M>> implements LightStorageSnapshotAccess {

    @Shadow
    @Final
    protected LightChunkGetter chunkSource;

    @Shadow
    @Final
    protected M updatingSectionData;

    @Shadow
    protected volatile M visibleSectionData;

    @Shadow
    @Final
    protected LongSet changedSections;

    @Shadow
    @Final
    protected LongSet sectionsAffectedByLightUpdates;

    @Shadow
    @Final
    private LightLayer layer;

    /** 首次发布时再根据区块提供器确定光照引擎归属。 */
    private ClientLightSnapshotPolicy rtxremix$snapshotPolicy;

    /** 仅供集成服务端使用，客户端或禁用优化时为空。 */
    private ServerLightSnapshot rtxremix$serverSnapshot;

    private boolean rtxremix$classified;

    @Inject(method = "swapSectionMap", at = @At("HEAD"), cancellable = true)
    private void rtxremix$publishSnapshotForCapture(CallbackInfo ci) {
        rtxremix$classify();
        if (rtxremix$serverSnapshot != null) {
            rtxremix$publishServerOverlay();
            ci.cancel();
            return;
        }
        Decision decision = rtxremix$snapshotPolicy.onNotifyChanges(
                MinecraftRuntime.isRtxEnabled(), VanillaSectionBuilds.anyInFlight());
        switch (decision) {
            case ALIAS_LIVE_MAP -> {
                visibleSectionData = updatingSectionData;
                changedSections.clear();
                SkippedSectionRebuilds.recordLightOnly(sectionsAffectedByLightUpdates.size());
                sectionsAffectedByLightUpdates.clear();
                ci.cancel();
            }
            case REPUBLISH_THEN_VANILLA -> rtxremix$publishRealCopy();
            case VANILLA -> {
            }
        }
    }

    @Override
    public void rtxremix$publishRealSnapshot() {
        if (rtxremix$snapshotPolicy != null && rtxremix$snapshotPolicy.releaseLiveMap()) {
            rtxremix$publishRealCopy();
        }
    }

    /** 原版发布副本时关闭查询缓存，避免读线程之间修改共享缓存。 */
    private void rtxremix$publishRealCopy() {
        M copy = updatingSectionData.copy();
        copy.disableCache();
        visibleSectionData = copy;
        changedSections.clear();
    }

    /** 保留原版通知顺序，以分层视图代替整张表的克隆。 */
    @SuppressWarnings("unchecked")
    private void rtxremix$publishServerOverlay() {
        if (!changedSections.isEmpty()) {
            M snapshot;
            if (updatingSectionData instanceof SkyLightSectionStorage.SkyDataLayerStorageMap sky) {
                ServerLightSnapshot.Published published =
                        rtxremix$serverSnapshot.publish(updatingSectionData.map, sky.topSections, changedSections);
                snapshot = (M) new SkyLightSectionStorage.SkyDataLayerStorageMap(published.sections(), published.columns(), sky.currentLowestY);
            } else {
                ServerLightSnapshot.Published published =
                        rtxremix$serverSnapshot.publish(updatingSectionData.map, null, changedSections);
                snapshot = (M) new BlockLightSectionStorage.BlockDataLayerStorageMap(published.sections());
            }
            snapshot.disableCache();
            visibleSectionData = snapshot;
            changedSections.clear();
        }
        if (!sectionsAffectedByLightUpdates.isEmpty()) {
            for (LongIterator sections = sectionsAffectedByLightUpdates.iterator(); sections.hasNext(); ) {
                chunkSource.onLightUpdate(layer, SectionPos.of(sections.nextLong()));
            }
            sectionsAffectedByLightUpdates.clear();
        }
    }

    private void rtxremix$classify() {
        if (rtxremix$classified) {
            return;
        }
        rtxremix$classified = true;
        boolean clientEngine = chunkSource.getLevel() instanceof ClientLevel;
        rtxremix$snapshotPolicy = new ClientLightSnapshotPolicy(
                clientEngine, ClientLightSnapshotPolicy.ALIAS_ALLOWED);
        if (!clientEngine && ClientLightSnapshotPolicy.ALIAS_ALLOWED) {
            rtxremix$serverSnapshot = new ServerLightSnapshot();
        }
    }
}
