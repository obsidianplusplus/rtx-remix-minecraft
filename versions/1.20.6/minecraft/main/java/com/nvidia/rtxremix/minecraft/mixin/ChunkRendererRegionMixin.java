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

/** 渲染区域持有二维网格中每一份快照的引用，重建任务结束后只释放一次。 */
@Mixin(RenderChunkRegion.class)
public abstract class ChunkRendererRegionMixin
        implements RegionSnapshotRelease, RegionSnapshotOwner {

    @Shadow
    @Final
    protected RenderChunk[][] chunks;

    private final AtomicBoolean rtxremix$retained = new AtomicBoolean();
    private final AtomicBoolean rtxremix$released = new AtomicBoolean();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void rtxremix$retainSnapshots(CallbackInfo ci) {
        rtxremix$retainSnapshots();
    }

    @Override
    public void rtxremix$retainSnapshots() {
        if (!rtxremix$retained.compareAndSet(false, true)) {
            return;
        }
        for (RenderChunk[] row : chunks) {
            for (RenderChunk snapshot : row) {
                ((RegionSnapshotRelease) snapshot).rtxremix$retain();
            }
        }
    }

    @Override
    public void rtxremix$retain() {
        throw new UnsupportedOperationException("一个渲染区域只能由一个重建任务持有");
    }

    @Override
    public void rtxremix$release() {
        if (!rtxremix$released.compareAndSet(false, true)) {
            return;
        }
        for (RenderChunk[] row : chunks) {
            for (RenderChunk snapshot : row) {
                ((RegionSnapshotRelease) snapshot).rtxremix$release();
            }
        }
    }
}
