/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/** 记录每个区段槽位最近构建时可见的水平相邻区块列。 */
public interface BuiltChunkNeighbourhoodAccess {

    int rtxremix$snapshotMask();

    /** 相邻列卸载或即将替换时，清除其记录。 */
    void rtxremix$clearSnapshotBit(int bit);
}
