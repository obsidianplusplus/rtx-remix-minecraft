/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

/** 在原版初始化共享后台线程池之前限制其最大规模。 */
public final class WorkerPoolPolicy {
    public static final String PROPERTY = "max.bg.threads";
    public static final int MAX_THREADS = 8;

    private WorkerPoolPolicy() {}

    /** 沿用原版从可用处理器数推算工作线程数的方式，同时施加模组上限。 */
    public static int choose(int availableProcessors) {
        return Math.max(1, Math.min(MAX_THREADS, availableProcessors - 1));
    }

    /** 在原版创建线程池之前安装默认配置，保留显式设置的值。 */
    public static int applyDefault() {
        if (System.getProperty(PROPERTY) != null) {
            return -1;
        }
        int threads = choose(Runtime.getRuntime().availableProcessors());
        System.setProperty(PROPERTY, Integer.toString(threads));
        return threads;
    }
}
