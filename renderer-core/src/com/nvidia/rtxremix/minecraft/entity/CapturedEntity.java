/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import java.util.List;

/** 单次完整实体捕获的零拷贝视图。 */
public interface CapturedEntity {
    Object owner();
    double worldX();
    double worldY();
    double worldZ();
    List<? extends CapturedEntityLayer> layers();
    float[] boneData();
    int boneCount();
    boolean firstPersonLocalPlayer();
}
