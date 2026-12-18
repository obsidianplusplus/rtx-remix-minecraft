/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

/** 用发光面积乘以圆周率和辐亮度的亮度分量估算方块光源功率。该值对应 Remix 采样器在除以距离平方之前的光源权重。 */
public final class LightPowerPolicy {

    public static final float RADIANCE_PER_LIGHT_LEVEL = 5.0f;
    private static final float PI = (float) Math.PI;

    private LightPowerPolicy() {}

    /** 按 BT.709 系数计算线性 RGB 辐亮度的亮度。 */
    public static float luminance(float r, float g, float b) {
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    /** 球体和圆柱使用半径，圆柱另需轴长。矩形使用宽高，圆盘使用两个方向的半径。辐亮度参数应为应用全部倍率后的线性 RGB 值。 */
    public static float of(LightShape shape, float radius, float axisLength, float xSize, float ySize,
                           float radianceR, float radianceG, float radianceB) {
        final float area;
        switch (shape) {
            case SPHERE:
                area = 4f * PI * radius * radius;
                break;
            case CYLINDER:
                area = 2f * PI * radius * axisLength;
                break;
            case RECT:
                area = xSize * ySize;
                break;
            case DISK:
                area = PI * xSize * ySize;
                break;
            default:
                throw new IllegalArgumentException("Unknown light shape: " + shape);
        }
        return area * PI * luminance(radianceR, radianceG, radianceB);
    }
}
