/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

/** 渲染区域对同一份区块快照只获取一次所有权，多次调用不会重复计数。 */
public interface RegionSnapshotOwner {
    void rtxremix$retainSnapshots();
}
