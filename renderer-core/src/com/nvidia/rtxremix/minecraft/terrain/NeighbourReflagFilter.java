/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 判断原版在区块加载时对相邻区段的重建标记中，哪些确实需要重建。
 *
 * <p>区块列加载后，原版标记周围 3×3×3 个区段，使先前缺少该列时捕获的区段能重新捕获。Remix 只读取渲染线程安排构建时取得的 3×3 列区域快照，
 * 所以只有快照中缺少新加载的列时，重新标记才可能改变几何数据。每个已构建区段的槽位用 8 位掩码记录当时可见的八个水平相邻列。
 * 触发标记的列若已置位，就忽略此次请求。
 *
 * <p>约束如下。仅当槽位当前待发布或已发布的捕获在拍摄快照时已加载相邻列 (DX[k], DZ[k])，并且此后该列既未卸载也未原地重载，
 * 掩码的第 k 位才可为 1。掩码只允许在渲染线程读写。
 */
public final class NeighbourReflagFilter {
    public static final String PROPERTY = "rtxremix.chunk.neighbourReflagFilter";

    /** 只读取一次。整个会话使用同一模式，无需重新推导各槽位的掩码。 */
    public static final boolean ENABLED = enabledFrom(System.getProperty(PROPERTY));

    /** 以区块列为单位的水平相邻偏移。掩码第 k 位代表相邻列 (DX[k], DZ[k])。 */
    public static final int[] DX = {-1, 0, 1, -1, 1, -1, 0, 1};
    public static final int[] DZ = {-1, -1, -1, 0, 0, 1, 1, 1};
    public static final int NEIGHBOUR_COUNT = 8;
    public static final int COMPLETE = 0xFF;

    /** 原版 shouldBuild 允许距离相机 24 个方块以内的区段跳过相邻区块要求。 */
    private static final double NEAR_CAMERA_SQUARED_DISTANCE = 576.0;

    private static final AtomicInteger KEPT = new AtomicInteger();
    private static final AtomicInteger INCOMPLETE_FIRST_BUILDS = new AtomicInteger();

    /** 加载一列时对其水平相邻槽位采取的操作。 */
    public enum Decision {
        /** 槽位上次捕获时未见过该列，按原版重新标记。 */
        FLAG,
        /** 此槽位已容纳另一区段，原版标记会导致无关区段被重建。 */
        SKIP_NOT_RESIDENT,
        /** 已有待执行的重建任务，将在本次加载后取得世界快照。 */
        SKIP_AWAITING_BUILD,
        /** 槽位上次的快照已包含该列，重建只会再次读取相同数据。 */
        DROP_IN_SNAPSHOT
    }

    private NeighbourReflagFilter() {
    }

    static boolean enabledFrom(String property) {
        return property == null || Boolean.parseBoolean(property);
    }

    /** 获取水平区块偏移 (dx, dz) 对应的相邻索引，两分量均在 -1 至 1 之间且不能同时为零。 */
    public static int neighbourIndex(int dx, int dz) {
        if (dx < -1 || dx > 1 || dz < -1 || dz > 1 || (dx == 0 && dz == 0)) {
            throw new IllegalArgumentException("not a horizontal neighbour offset: " + dx + ", " + dz);
        }
        int linear = (dz + 1) * 3 + (dx + 1);
        return linear < 4 ? linear : linear - 1;
    }

    /** 从第 k 个相邻列的位置看中心列时，对应的反向索引。 */
    public static int mirroredIndex(int k) {
        return neighbourIndex(-DX[k], -DZ[k]);
    }

    /** 相邻列索引 k 对应的掩码位。 */
    public static int bit(int k) {
        return 1 << k;
    }

    /**
     * 指定区段 Y 值是否有独立槽位。原版通过 floorMod 把世界上下边界外紧邻的光照区段映射到远端槽位，导致无关区段重建。
     */
    public static boolean sectionInRange(int sy, int bottomSection, int sizeY) {
        return sy >= bottomSection && sy < bottomSection + sizeY;
    }

    /**
     * 加载区块列时对单个槽位应用相邻区段规则。
     * @param resident 槽位是否持有该相邻位置的区段
     * @param needsRebuild 原版槽位的待重建标志
     * @param snapshotMask 槽位记录的快照掩码
     * @param loaderBit 从槽位看新加载列时对应的掩码位
     */
    public static Decision decideNeighbour(boolean resident, boolean needsRebuild, int snapshotMask, int loaderBit) {
        if (!resident) {
            return Decision.SKIP_NOT_RESIDENT;
        }
        if (needsRebuild) {
            return Decision.SKIP_AWAITING_BUILD;
        }
        if ((snapshotMask & loaderBit) != 0) {
            return Decision.DROP_IN_SNAPSHOT;
        }
        return Decision.FLAG;
    }

    /**
     * 原版近相机豁免范围外的区段首次构建时，快照中缺少相邻列。该列加载后仍会像原版一样重新标记并重建区段，计数反映过滤器无法消除的开销。
     */
    public static boolean isIncompleteFirstBuild(boolean firstBuild, double squaredCameraDistance, int mask) {
        return firstBuild && squaredCameraDistance > NEAR_CAMERA_SQUARED_DISTANCE && mask != COMPLETE;
    }

    /** 记录因槽位快照中缺少该列而保留的一次相邻重建标记。 */
    public static void recordKept() {
        KEPT.incrementAndGet();
    }

    /** 返回并清零保留的标记数，供逐帧地形统计使用。 */
    public static int drainKept() {
        return KEPT.getAndSet(0);
    }

    /** 记录一次缺少相邻列的远处区段首次构建。 */
    public static void recordIncompleteFirstBuild() {
        INCOMPLETE_FIRST_BUILDS.incrementAndGet();
    }

    /** 返回并清零首次构建时快照不完整的区段数，供逐帧地形统计使用。 */
    public static int drainIncompleteFirstBuilds() {
        return INCOMPLETE_FIRST_BUILDS.getAndSet(0);
    }

    /** 启动时用一行日志记录本次运行的配置。 */
    public static String effectiveStateLine() {
        return ENABLED
                ? "Chunk-load neighbour re-flags: filtered by snapshot mask (" + PROPERTY + "=true)"
                : "Chunk-load neighbour re-flags: vanilla 3x3x3 (" + PROPERTY + "=false)";
    }
}
