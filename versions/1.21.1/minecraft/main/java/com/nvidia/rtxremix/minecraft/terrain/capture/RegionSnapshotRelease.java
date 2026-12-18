/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

/** 跟踪区域快照对池化存储的所有权。 */
public interface RegionSnapshotRelease {
    /** 区域接管区块快照时增加一个引用。 */
    void rtxremix$retain();

    /** 释放一个引用，最后一个引用释放后归还存储。 */
    void rtxremix$release();
}
