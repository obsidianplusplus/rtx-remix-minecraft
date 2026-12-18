/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.sky;

/** 访问原版星空生成器生成的顶点位置。 */
public interface WorldRendererStarAccess {

    /** 返回仅含位置的星空顶点副本，避免调用方修改原版数据。 */
    float[] rtxremix$copyStarVertices();
}
