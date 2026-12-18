/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

/** 游戏窗口失去焦点时使用的帧率限制。 */
public final class UnfocusedFrameratePolicy {

    public static final int MIN = 10;
    /** 原版最大帧率以每秒十帧为调整步长，并保留不限帧率的档位。 */
    public static final int STEP = 10;
    /** 每帧一百毫秒，后台窗口约以每秒十帧运行。 */
    public static final int DEFAULT = 10;

    private static int limit = DEFAULT;

    private UnfocusedFrameratePolicy() {}

    public static int get() {
        return limit;
    }

    public static void set(int framerate) {
        limit = framerate;
    }

    /** 根据原版当前帧率上限和窗口焦点状态计算实际限制。 */
    public static int apply(int vanillaLimit) {
        return Math.min(vanillaLimit, limit);
    }
}
