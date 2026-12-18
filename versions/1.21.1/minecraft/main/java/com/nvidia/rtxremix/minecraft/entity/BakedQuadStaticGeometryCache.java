/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 由混入附加到原版烘焙四边形上的静态几何缓存。每次复用前需验证源顶点内容。 */
public interface BakedQuadStaticGeometryCache {

    boolean rtxremix$matchesStaticGeometry(int[] vertexData,
                                            int texcoordBoundsMin,
                                            int texcoordBoundsMax);

    long rtxremix$getStaticGeometryHash();

    void rtxremix$setStaticGeometryHash(long hash,
                                         int[] vertexData,
                                         int texcoordBoundsMin,
                                         int texcoordBoundsMax);
}
