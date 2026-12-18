/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 只保留实体身份用于跨帧匹配。原版渲染状态每帧重建，不能作为保留实例的键。 */
public interface EntityOwner26 {
    void rtxremix$setOwner(Object owner);
    Object rtxremix$owner();
}
