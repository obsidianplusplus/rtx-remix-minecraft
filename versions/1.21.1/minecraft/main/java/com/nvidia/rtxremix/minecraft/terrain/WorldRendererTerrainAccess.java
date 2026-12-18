/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import it.unimi.dsi.fastutil.longs.LongSet;

/** 由世界渲染器负责的地形重建调度接口。 */
public interface WorldRendererTerrainAccess {

    /** 返回原版当前保留已构建数据的区段。重载前需先保存副本。 */
    LongSet rtxremix$builtSectionPositions();

    /** 将给定集合中已加载、非空且光照就绪的区段加入重新捕获队列。 */
    LongSet rtxremix$queueSectionsForRemix(LongSet sections);

    /** 仅在构建槽位仍匹配目标区段时申请原版重建。 */
    void rtxremix$scheduleResidentSectionRebuild(int cx, int sy, int cz);

    /** 清除各区域快照中关于指定区块列已加载的记录。 */
    void rtxremix$onNeighbourColumnInvalidated(int cx, int cz);
}
