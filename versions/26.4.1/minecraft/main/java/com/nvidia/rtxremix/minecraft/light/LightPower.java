/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import com.nvidia.rtxremix.minecraft.light.LightEntry.ColorOverride;

/** 保持 1.21.1 内置火把半径和辐亮度，地形剔除和实际放置的光源使用同一功率基准。 */
public final class LightPower {
    public static final ColorOverride TORCH_COLOR = ColorOverride.of(1f, 0.35f, 0.1f);
    public static final float TORCH_RADIUS = 0.2f * 0.4f;
    public static final float TORCH_SCALE = 3f * 7.5f;

    private LightPower() {}

    public static float torchReference() {
        float intensity = 14 * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL * TORCH_SCALE;
        return LightPowerPolicy.of(LightShape.SPHERE, TORCH_RADIUS, 0, 0, 0,
                TORCH_COLOR.r() * intensity, TORCH_COLOR.g() * intensity, TORCH_COLOR.b() * intensity);
    }
}
