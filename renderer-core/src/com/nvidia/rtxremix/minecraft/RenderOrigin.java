/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 提交到 Remix 的坐标都相对此原点。在双精度下先减去原点，再转换成单精度，避免远离世界中心时出现抖动。 */
public final class RenderOrigin {

    private static final Logger LOGGER = LoggerFactory.getLogger(RenderOrigin.class);

    /** 渲染原点所在网格的间距，单位为方块。 */
    public static final int GRID = 512;

    private static final boolean ENABLED =
            Boolean.parseBoolean(System.getProperty("rtxremix.renderOrigin", "true"));

    /** 通知运行时移动世界原点。 */
    @FunctionalInterface
    public interface Mover {
        /** 请求运行时将原点移动到给定坐标并返回结果。 */
        int move(double x, double y, double z);
    }

    private final Mover mover;
    private boolean enabled;
    private Object world;
    private double x;
    private double y;
    private double z;

    public RenderOrigin(Mover mover) {
        this(mover, ENABLED);
    }

    /** 禁用原点移动时固定使用世界坐标原点。 */
    RenderOrigin(Mover mover, boolean enabled) {
        this.mover = mover;
        this.enabled = enabled;
    }

    /** 只在世界渲染帧开始、任何几何提交之前，将原点移到相机附近的网格点。 */
    public boolean update(Object world, double cameraX, double cameraY, double cameraZ) {
        boolean newWorld = world != this.world;
        this.world = world;
        if (!enabled || !newWorld && near(cameraX, cameraY, cameraZ)) {
            return false;
        }
        double newX = snap(cameraX);
        double newY = snap(cameraY);
        double newZ = snap(cameraZ);
        if (newX == x && newY == y && newZ == z) {
            return false;
        }
        int result = mover.move(newX, newY, newZ);
        if (result != ErrorCode.SUCCESS) {
            LOGGER.error("Remix refused to move the world origin to ({}, {}, {}): {}; "
                            + "positions stay relative to ({}, {}, {}) for the rest of the session",
                    (long) newX, (long) newY, (long) newZ, ErrorCode.toString(result),
                    (long) x, (long) y, (long) z);
            enabled = false;
            return false;
        }
        x = newX;
        y = newY;
        z = newZ;
        LOGGER.info("Render origin moved to ({}, {}, {})", (long) x, (long) y, (long) z);
        return true;
    }

    /** 离开世界时清除记录，下一次进入世界重新确定原点。 */
    public void reset() {
        world = null;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    /** 将世界横坐标转换为提交给 Remix 的相对 X 坐标。 */
    public float relativeX(double worldX) {
        return (float) (worldX - x);
    }

    /** 将世界高度转换为提交给 Remix 的相对 Y 坐标。 */
    public float relativeY(double worldY) {
        return (float) (worldY - y);
    }

    /** 将世界纵坐标转换为提交给 Remix 的相对 Z 坐标。 */
    public float relativeZ(double worldZ) {
        return (float) (worldZ - z);
    }

    /** 取最接近指定坐标的网格间距整数倍。 */
    public static double snap(double coordinate) {
        return Math.floor(coordinate / GRID + 0.5) * GRID;
    }

    private boolean near(double cameraX, double cameraY, double cameraZ) {
        return Math.abs(cameraX - x) <= GRID
                && Math.abs(cameraY - y) <= GRID
                && Math.abs(cameraZ - z) <= GRID;
    }
}
