/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.LevelChunk;

/** 缓存区块持有者在服务端每刻区块列表中的条目，避免重复分配。 */
public interface ChunkHolderTickEntry {
    ServerChunkCache.ChunkAndHolder rtxremix$tickEntry(LevelChunk chunk);
}
