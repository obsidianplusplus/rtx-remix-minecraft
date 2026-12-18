/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import java.util.concurrent.atomic.AtomicInteger;

/** 统计 Remix 不会使用、因而被模组忽略的原版区段重建请求。 */
public final class SkippedSectionRebuilds {
    private static final AtomicInteger LIGHT_ONLY = new AtomicInteger();
    private static final AtomicInteger NEIGHBOUR_IN_SNAPSHOT = new AtomicInteger();

    private SkippedSectionRebuilds() {
    }

    /** 记录一次仅因客户端光照引擎改变区段光照而触发的重建。 */
    public static void recordLightOnly() {
        recordLightOnly(1);
    }

    /** 记录同一轮光照处理一起跳过的 {@code count} 次此类重建。 */
    public static void recordLightOnly(int count) {
        LIGHT_ONLY.addAndGet(count);
    }

    /** 返回并清零仅因光照跳过的重建数，供逐帧地形统计使用。 */
    public static int drainLightOnly() {
        return LIGHT_ONLY.getAndSet(0);
    }

    /** 记录一次因槽位快照已含该列而跳过的加载相邻列重建标记。 */
    public static void recordNeighbourInSnapshot() {
        NEIGHBOUR_IN_SNAPSHOT.incrementAndGet();
    }

    /** 返回并清零跳过的相邻重建标记数，供逐帧地形统计使用。 */
    public static int drainNeighbourInSnapshot() {
        return NEIGHBOUR_IN_SNAPSHOT.getAndSet(0);
    }
}
