/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

/** 按区段坐标访问原版构建区段的槽位。 */
public interface BuiltChunkStorageSectionAccess {

    /** 仅当槽位仍对应给定区段时标记为需要重建。 */
    void rtxremix$scheduleRebuildIfResident(int cx, int sy, int cz);

    /** 处理区块加载或光照数据引起的一次重新标记请求。 */
    void rtxremix$flagLoadedSection(int cx, int sy, int cz);

    /** 在所有常驻区段的邻域快照中清除指定区块列的标记位。 */
    void rtxremix$clearNeighbourSnapshotBits(int cx, int cz);
}
