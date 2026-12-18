/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

/** 渲染区域构建器暂时持有的区块快照引用。 */
public interface RegionBuilderRelease {
    /** 释放构建器创建的每份快照。其他持有者仍可使用各自的引用。 */
    void rtxremix$releaseSnapshots();
}
