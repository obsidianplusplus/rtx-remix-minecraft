/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

/** 选择本版鼠标更新调用，供 Mixin 在编译时映射性能计时区间。 */
public final class MouseTickTarget {
    public static final String METHOD = "Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V";

    private MouseTickTarget() {}
}
