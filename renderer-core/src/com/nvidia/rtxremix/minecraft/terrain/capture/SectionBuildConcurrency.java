/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 限制原版同时构建的区块区段数量。
 *
 * <p>原版按逻辑处理器数量分配区段构建缓冲区，共享的 {@code Worker-Main} 线程池则比逻辑处理器数少一个线程。
 * 在 32 线程机器上，跨越区块边界可能同时触发 31 次区段构建。每次构建均内联执行 Remix 捕获时，
 * 这些任务会与渲染线程、DXVK 的 CS 线程和网格合并线程池争用所有核心，使当帧耗时增加数十毫秒。
 * 只让少量构建器并行反而能更快完成并稳定帧时间，同样的区段吞吐量平均只需要约两个核心。
 *
 * <p>这里只限制并发构建数，已排队的区段仍按顺序构建，工作线程池仍可用于区块加载和光照计算。
 */
public final class SectionBuildConcurrency {

    private static final Logger LOGGER = LoggerFactory.getLogger(SectionBuildConcurrency.class);
    private static final int DEFAULT_MAX_BUILDERS = 8;
    private static final String PROPERTY = "rtxremix.chunk.sectionBuilders";

    private SectionBuildConcurrency() {
    }

    /**
     * 根据原版选定的逻辑处理器数量，返回应分配的区段构建器数量。
     */
    public static int cap(int vanillaBuilders) {
        int requested = Integer.getInteger(PROPERTY, DEFAULT_MAX_BUILDERS);
        int builders = Math.max(1, Math.min(requested, vanillaBuilders));
        LOGGER.info("Section builders: {} (vanilla would allocate {}, {}={})",
                builders, vanillaBuilders, PROPERTY, requested);
        return builders;
    }
}
