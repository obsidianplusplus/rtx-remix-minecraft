/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

/** 构造原版可见性状态时使用的可复用缓冲区。 */
public interface RenderableChunksBuffers {
    ChunkInfoPool rtxremix$infoPool();
}
