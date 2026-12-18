/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.RenderRegionStoragePool;
import com.nvidia.rtxremix.minecraft.terrain.capture.RegionSnapshotRelease;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/** 区域快照的方块状态副本从复用池取得底层存储。 */
@Mixin(RenderChunk.class)
public abstract class RenderedChunkMixin implements RegionSnapshotRelease {

    @Shadow
    @Final
    private List<PalettedContainer<BlockState>> sections;

    private final AtomicInteger rtxremix$regions = new AtomicInteger();

    @Override
    public void rtxremix$retain() {
        rtxremix$regions.incrementAndGet();
    }

    @Override
    public void rtxremix$release() {
        if (rtxremix$regions.decrementAndGet() != 0 || sections == null) {
            return;
        }
        for (PalettedContainer<BlockState> container : sections) {
            if (container != null && container.data.storage() instanceof SimpleBitStorage packed) {
                RenderRegionStoragePool.release(packed.getRaw());
            }
        }
        // 最后一个持有者释放后立即断开快照引用，使过期访问尽早暴露。
        sections.clear();
    }
}
