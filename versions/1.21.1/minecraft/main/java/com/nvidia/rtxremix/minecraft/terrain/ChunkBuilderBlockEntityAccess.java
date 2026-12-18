/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/** 读取该区段上次构建时记录的方块实体存在标记。 */
public interface ChunkBuilderBlockEntityAccess {
    boolean rtxremix$hasBlockEntities();
}
