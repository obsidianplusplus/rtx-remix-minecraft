/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.RegionSnapshotRelease;
import com.nvidia.rtxremix.minecraft.terrain.capture.RegionSnapshotOwner;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.world.level.Level;

/** 渲染区域为九个区块快照分别保留一个引用。 */
@Mixin(RenderChunkRegion.class)
public abstract class ChunkRendererRegionMixin
        implements RegionSnapshotRelease, RegionSnapshotOwner {

    @Shadow
    @Final
    protected RenderChunk[] chunks;

    private final AtomicBoolean rtxremix$retained = new AtomicBoolean();
    private final AtomicBoolean rtxremix$released = new AtomicBoolean();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void rtxremix$retainSnapshots(Level world, int chunkX, int chunkZ, RenderChunk[] renderedChunks, CallbackInfo ci) {
        rtxremix$retainSnapshots();
    }

    @Override
    public void rtxremix$retainSnapshots() {
        if (!rtxremix$retained.compareAndSet(false, true)) {
            return;
        }
        for (RenderChunk snapshot : chunks) {
            ((RegionSnapshotRelease) snapshot).rtxremix$retain();
        }
    }

    @Override
    public void rtxremix$retain() {
        throw new UnsupportedOperationException("regions are held by exactly one rebuild task");
    }

    @Override
    public void rtxremix$release() {
        if (!rtxremix$released.compareAndSet(false, true)) {
            return;
        }
        for (RenderChunk snapshot : chunks) {
            ((RegionSnapshotRelease) snapshot).rtxremix$release();
        }
    }
}
