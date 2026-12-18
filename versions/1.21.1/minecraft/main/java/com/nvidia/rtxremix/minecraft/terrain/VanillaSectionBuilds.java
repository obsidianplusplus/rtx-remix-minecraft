/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** 统计未开启 RTX 捕获的原版区段构建任务。这些任务可能在工作线程读取客户端光照。 */
public final class VanillaSectionBuilds {
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();

    private VanillaSectionBuilds() {
    }

    /** 登记在当前线程启动的构建任务，锁定启动时的捕获状态。 */
    public static boolean beginBuild(BooleanSupplier captureGate) {
        IN_FLIGHT.incrementAndGet();
        boolean capturing = captureGate.getAsBoolean();
        if (capturing) {
            IN_FLIGHT.decrementAndGet();
        }
        return capturing;
    }

    /** 注销开始时选择原版路径的构建任务。 */
    public static void endBuild(boolean capturing) {
        if (!capturing) {
            IN_FLIGHT.decrementAndGet();
        }
    }

    /** 判断当前是否还有可能在工作线程读取客户端光照的任务。 */
    public static boolean anyInFlight() {
        return IN_FLIGHT.get() > 0;
    }
}
