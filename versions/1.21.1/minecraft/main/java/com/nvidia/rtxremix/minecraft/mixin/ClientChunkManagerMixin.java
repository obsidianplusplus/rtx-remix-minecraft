/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.WorldRendererTerrainAccess;
import com.nvidia.rtxremix.minecraft.terrain.SkippedSectionRebuilds;
import com.nvidia.rtxremix.minecraft.terrain.LocalChunkBatchPacing;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** 管理客户端区块变更触发的区段重建。 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkManagerMixin {

    /** 捕获期间忽略仅由客户端光照变化引起的区段重建。 */
    @Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true)
    private void rtxremix$skipLightOnlyRebuild(LightLayer type, SectionPos pos, CallbackInfo ci) {
        if (MinecraftRuntime.isRtxEnabled()) {
            SkippedSectionRebuilds.recordLightOnly();
            ci.cancel();
        }
    }

    /** 同一位置重新加载会原地替换区块内容，需要重新检查邻居记录。 */
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"))
    private void rtxremix$invalidateNeighboursOnInPlaceReload(
            int x,
            int z,
            FriendlyByteBuf buf,
            CompoundTag nbt,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
            CallbackInfoReturnable<LevelChunk> cir) {
        if (!MinecraftRuntime.isRtxEnabled()) {
            return;
        }
        ClientChunkCache self = (ClientChunkCache) (Object) this;
        if (self.getChunk(x, z, ChunkStatus.FULL, false) == null) {
            return;
        }
        if (Minecraft.getInstance().levelRenderer instanceof WorldRendererTerrainAccess access) {
            access.rtxremix$onNeighbourColumnInvalidated(x, z);
        }
    }

    // 数据包应用只发生在渲染线程，可用字段传递单次调用的状态。
    private static long rtxremix$applyStartNanos;

    /** 统计单个区块应用耗时，供本地批量交付控制器计算预算。 */
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"))
    private void rtxremix$beginApplyTiming(
            int x,
            int z,
            FriendlyByteBuf buf,
            CompoundTag nbt,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
            CallbackInfoReturnable<LevelChunk> cir) {
        if (LocalChunkBatchPacing.ENABLED) {
            rtxremix$applyStartNanos = System.nanoTime();
        }
    }

    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void rtxremix$endApplyTiming(
            int x,
            int z,
            FriendlyByteBuf buf,
            CompoundTag nbt,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
            CallbackInfoReturnable<LevelChunk> cir) {
        if (LocalChunkBatchPacing.ENABLED) {
            LocalChunkBatchPacing.recordApplyNanos(System.nanoTime() - rtxremix$applyStartNanos);
        }
    }

    // 卸载只在渲染线程发生，使用一对字段传递本次调用的信息。
    private static long rtxremix$unloadStartNanos;
    private static boolean rtxremix$unloadIsReal;

    /** 仅对客户端实际持有的区块统计卸载耗时，供批次节流使用。 */
    @Inject(method = "drop", at = @At("HEAD"))
    private void rtxremix$beginUnloadTiming(ChunkPos pos, CallbackInfo ci) {
        if (!LocalChunkBatchPacing.UNLOAD_ENABLED) {
            return;
        }
        ClientChunkCache self = (ClientChunkCache) (Object) this;
        rtxremix$unloadIsReal = self.getChunk(pos.x, pos.z, ChunkStatus.FULL, false) != null;
        rtxremix$unloadStartNanos = System.nanoTime();
    }

    @Inject(method = "drop", at = @At("RETURN"))
    private void rtxremix$endUnloadTiming(ChunkPos pos, CallbackInfo ci) {
        if (LocalChunkBatchPacing.UNLOAD_ENABLED && rtxremix$unloadIsReal) {
            LocalChunkBatchPacing.recordUnloadNanos(System.nanoTime() - rtxremix$unloadStartNanos);
        }
    }
}
