/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/** 利用高度图更新单个区块的天光表面调色板。 */
public interface SkyLightSurfaceAccess {

    /** 从区块的区段数据重新计算各列的天光表面。 */
    void rtxremix$refreshSurfaceY(ChunkAccess chunk, Heightmap worldSurface);
}
