/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.block;

/** 铜信标各转动轴可分别选用的动画模式。 */
public enum CopperBeaconAnimationMode {
    STATIC,
    ROTATE,
    OSCILLATE,
    PATROL;

    static CopperBeaconAnimationMode byId(int id) {
        CopperBeaconAnimationMode[] values = values();
        return id >= 0 && id < values.length ? values[id] : STATIC;
    }
}
