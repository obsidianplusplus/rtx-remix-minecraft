/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LightPowerTest {

    private static final float PI = (float) Math.PI;

    @Test
    void powerIsShapeAreaTimesPiTimesLuminance() {
        // 白色辐射亮度为 1 时，亮度也是 1，因此功率等于面积乘以圆周率。
        assertEquals(4 * PI * PI, LightPower.of(LightShape.SPHERE, 1f, 0f, 0f, 0f, 1f, 1f, 1f), 1e-3f);
        assertEquals(2 * PI * PI, LightPower.of(LightShape.CYLINDER, 1f, 1f, 0f, 0f, 1f, 1f, 1f), 1e-3f);
        assertEquals(6 * PI, LightPower.of(LightShape.RECT, 0f, 0f, 2f, 3f, 1f, 1f, 1f), 1e-3f);
        assertEquals(PI * PI, LightPower.of(LightShape.DISK, 0f, 0f, 1f, 1f, 1f, 1f, 1f), 1e-3f);
    }

    @Test
    void luminanceIsBt709() {
        assertEquals(0.2126f, LightPower.luminance(1f, 0f, 0f), 1e-6f);
        assertEquals(0.7152f, LightPower.luminance(0f, 1f, 0f), 1e-6f);
        assertEquals(0.0722f, LightPower.luminance(0f, 0f, 1f), 1e-6f);
    }

    @Test
    void theTorchReferenceMatchesTheShippedRule() {
        // 火把的光照等级为 14，乘以 5 和 3，配置倍率为 7.5，颜色为 (1, 0.35, 0.1)，薄球半径为 0.2 × 0.4。
        // 改变任一项都意味着要重新校准所有 light.reach 值，因此在此固定这些参数。
        assertEquals(187.1f, LightPower.torchReference(), 0.5f);
    }
}
