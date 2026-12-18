/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/** 记录最近一次发布的区段是否包含需要绘制的方块实体。 */
public interface ChunkBuilderBlockEntityAccess {
    boolean rtxremix$hasBlockEntities();
    void rtxremix$published();
}
