/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 决定客户端应用区块数据时是否用高度图确定天光扫描起点。 */
public final class SkyLightSurfaceScanPolicy {
    public static final String PROPERTY = "rtxremix.light.vanillaSurfaceScan";

    /** 配置在整个会话期间保持一致，只读取一次。 */
    public static final boolean SEED_ALLOWED = seedAllowedFrom(System.getProperty(PROPERTY));

    private static final Logger LOGGER = LoggerFactory.getLogger(SkyLightSurfaceScanPolicy.class);
    private static final AtomicInteger SEEDED = new AtomicInteger();
    private static final AtomicBoolean MISSING_HEIGHTMAP_REPORTED = new AtomicBoolean();

    private SkyLightSurfaceScanPolicy() {
    }

    static boolean seedAllowedFrom(String property) {
        return !Boolean.parseBoolean(property);
    }

    /** 当前数据包没有可用高度图时必须回到原版扫描。 */
    public static boolean seedFromHeightmap(boolean seedAllowed, boolean worldSurfaceInPacket) {
        return seedAllowed && worldSurfaceInPacket;
    }

    /** 记录一次使用高度图的扫描，供每帧地形统计使用。 */
    public static void recordSeeded() {
        SEEDED.incrementAndGet();
    }

    /** 记录收到缺少地表高度图的数据包。 */
    public static boolean noteMissingHeightmap() {
        if (!MISSING_HEIGHTMAP_REPORTED.compareAndSet(false, true)) {
            return false;
        }
        LOGGER.info("Chunk packets carry no WORLD_SURFACE heightmap; the client sky-light surface scan takes vanilla's full walk for them");
        return true;
    }

    /** 读取并清零从地表高度开始扫描的次数。 */
    public static int drainSeeded() {
        return SEEDED.getAndSet(0);
    }

    /** 启动时打印策略，便于复现实验条件。 */
    public static String effectiveStateLine() {
        return SEED_ALLOWED
                ? "Client sky-light surface scan: seeded from the WORLD_SURFACE heightmap (" + PROPERTY + "=false)"
                : "Client sky-light surface scan: vanilla top-down walk (" + PROPERTY + "=true)";
    }
}
