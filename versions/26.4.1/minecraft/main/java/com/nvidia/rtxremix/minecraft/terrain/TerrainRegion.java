/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;

/** 区段快照沿用提取时的队列代次，任务实际开始时可能已经切换了世界。 */
public interface TerrainRegion {
    BlockDataQueue.CaptureToken rtxremix$captureToken();
}
