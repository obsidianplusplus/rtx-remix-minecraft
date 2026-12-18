/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/** 由光照存储混入实现的单个客户端光照快照控制接口。 */
public interface LightStorageSnapshotAccess {

    /** 如果当前发布的是实时映射，则在渲染线程将其替换为独立副本。 */
    void rtxremix$publishRealSnapshot();
}
