/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 保留实体提交所需的加载器接口。查询返回基本类型及已有的身份对象，避免逐部件创建临时对象。 */
public interface EntitySubmissionAdapter {
    int BEACON_LENS_NONE = 0;
    int BEACON_LENS_UNLIT = 1;
    int BEACON_LENS_EMISSIVE = 2;

    CapturedEntityGeometry createGeometryScratch();

    int beaconLensKind(Object owner, Object platformSprite);

    float beaconIntensityMultiplier(Object owner);
}
