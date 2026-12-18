/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import net.minecraft.core.Direction;
import net.minecraft.util.Mth;

/** 原版对远离相机的区段使用的视线探测。 */
public final class FarChunkProbe {

    /** 检查指定方块位置所在的区段是否存在。 */
    @FunctionalInterface
    public interface GraphLookup {
        boolean contains(int blockX, int blockY, int blockZ);
    }

    /** 当射线与相机的距离平方小于此阈值时结束探测。 */
    private static final double NEAR_CAMERA_DISTANCE_SQUARED = 3600.0;
    /** 低于此长度时，原版向量归一化将返回零向量。 */
    private static final double NORMALIZE_EPSILON = 1.0E-4;

    private FarChunkProbe() {}

    /** 从相邻区段的指定起点向相机方向执行探测。 */
    public static boolean reachesCamera(
            int originX, int originY, int originZ,
            Direction.Axis axis,
            int cameraSectionCenterX, int cameraSectionCenterY, int cameraSectionCenterZ,
            double cameraX, double cameraY, double cameraZ,
            double step,
            int worldTopYExclusive, int worldBottomY,
            GraphLookup graph) {
        double pointX = originX + (axis == Direction.Axis.X
                ? (cameraSectionCenterX > originX ? 16 : 0)
                : (cameraSectionCenterX < originX ? 16 : 0));
        double pointY = originY + (axis == Direction.Axis.Y
                ? (cameraSectionCenterY > originY ? 16 : 0)
                : (cameraSectionCenterY < originY ? 16 : 0));
        double pointZ = originZ + (axis == Direction.Axis.Z
                ? (cameraSectionCenterZ > originZ ? 16 : 0)
                : (cameraSectionCenterZ < originZ ? 16 : 0));

        double toCameraX = cameraX - pointX;
        double toCameraY = cameraY - pointY;
        double toCameraZ = cameraZ - pointZ;
        double length = Math.sqrt(toCameraX * toCameraX + toCameraY * toCameraY + toCameraZ * toCameraZ);
        double stepX = 0.0;
        double stepY = 0.0;
        double stepZ = 0.0;
        if (!(length < NORMALIZE_EPSILON)) {
            stepX = toCameraX / length * step;
            stepY = toCameraY / length * step;
            stepZ = toCameraZ / length * step;
        }

        while (true) {
            double remainingX = cameraX - pointX;
            double remainingY = cameraY - pointY;
            double remainingZ = cameraZ - pointZ;
            if (!(remainingX * remainingX + remainingY * remainingY + remainingZ * remainingZ
                    > NEAR_CAMERA_DISTANCE_SQUARED)) {
                return true;
            }
            pointX += stepX;
            pointY += stepY;
            pointZ += stepZ;
            if (pointY > (double) worldTopYExclusive || pointY < (double) worldBottomY) {
                return true;
            }
            if (!graph.contains(
                    Mth.floor(pointX), Mth.floor(pointY), Mth.floor(pointZ))) {
                return false;
            }
        }
    }
}
