/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.asset.RemixLight;

/**
 * 绘制循环使用的地形方块光源，包括原生句柄及范围剔除所需的位置和功率。{@link RemixLight} 在创建后不再保存这两项，
 * 因此单独记录。位置与用于比较的相机一样，采用世界坐标。
 *
 * <p>仅渲染线程使用。只在访问光源时写入绘制帧标记。若按列或区段整体跳过一组光源，
 * 无需逐光源写入，即可判定它们在本帧未绘制。
 */
public final class TerrainLight {

    private static final double FOUR_PI = 4.0 * Math.PI;
    /**
     * 上一帧已绘制的光源，直到权重降至阈值的 1/1.5 才停止绘制，距离约为原范围的 1.22 倍，避免边界处闪烁。
     */
    private static final float HYSTERESIS = 1.5f;

    public final RemixLight light;
    private double x, y, z;
    private float power;
    private long lastDrawnFrame = Long.MIN_VALUE;

    public TerrainLight(RemixLight light) {
        this.light = light;
    }

    /** 创建和更新时调用，记录光源位置和发光功率。 */
    public void place(double x, double y, double z, float power) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.power = power;
    }

    public float power() {
        return power;
    }

    public boolean drawnInFrame(long frame) {
        return lastDrawnFrame == frame;
    }

    /**
     * 判断本帧相机处的光源权重（功率 / (4πd²)）是否达到阈值。上一帧绘制过的光源按滞回区间判定，并记录结果。
     */
    public boolean shouldDraw(double camX, double camY, double camZ, float threshold, long frame) {
        double dx = x - camX, dy = y - camY, dz = z - camZ;
        double distanceSq = Math.max(1.0, dx * dx + dy * dy + dz * dz);
        double weight = power / (FOUR_PI * distanceSq);
        float floor = lastDrawnFrame == frame - 1 ? threshold / HYSTERESIS : threshold;
        boolean draw = weight >= floor;
        if (draw) lastDrawnFrame = frame;
        return draw;
    }

    /**
     * 以方块为单位的照射范围对应内置火把在该距离处的权重阈值。功率为 P 的光源可绘制至该范围乘以 sqrt(P / 火把功率) 的距离。
     */
    public static float thresholdFor(int reachBlocks, float referencePower) {
        double reach = Math.max(1, reachBlocks);
        return (float) (referencePower / (FOUR_PI * reach * reach));
    }
}
