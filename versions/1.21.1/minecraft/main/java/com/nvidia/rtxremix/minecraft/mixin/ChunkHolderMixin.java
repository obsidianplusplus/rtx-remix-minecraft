/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.ChunkHolderTickEntry;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;

/** 区块未替换时复用同一条区块与持有者配对记录，避免逐刻重建。 */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderMixin implements ChunkHolderTickEntry {

    private ServerChunkCache.ChunkAndHolder rtxremix$tickEntry;

    @Override
    public ServerChunkCache.ChunkAndHolder rtxremix$tickEntry(LevelChunk chunk) {
        ServerChunkCache.ChunkAndHolder entry = rtxremix$tickEntry;
        if (entry == null || entry.chunk() != chunk) {
            entry = new ServerChunkCache.ChunkAndHolder(chunk, (ChunkHolder) (Object) this);
            rtxremix$tickEntry = entry;
        }
        return entry;
    }
}
