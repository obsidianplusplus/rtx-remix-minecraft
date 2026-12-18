/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.resources.ResourceLocation;

class BuiltinEmissionTest {

    /** 在精灵 UV 空间中，16×16 布局里第 col 列、第 row 行纹素的中心。 */
    private static float texel(int index) {
        return (index + 0.5f) / 16f;
    }

    @Test
    void seaPickleBurnsAtTheTipAndFadesOutWithinTheSprout() {
        BuiltinEmission.Mask m = BuiltinEmission.SEA_PICKLE;
        float tip = m.factor(texel(1), texel(0));
        float second = m.factor(texel(2), texel(1));
        float third = m.factor(texel(13), texel(2));
        float fourth = m.factor(texel(14), texel(3));

        assertTrue(tip > 0.7f * BuiltinEmission.SEA_PICKLE_TIP_PEAK, "the tip row is hot: " + tip);
        assertTrue(tip > second && second > third && third > fourth, "monotonic fade down the sprout");
        assertTrue(second > 0.25f * tip, "the fade is gradual, not a single bright texel: " + second);
        assertTrue(fourth < 0.05f, "nearly out by the fourth row: " + fourth);
        assertEquals(0f, m.factor(texel(1), texel(4)), "the sprout's bottom row is dark");
    }

    @Test
    void seaPickleBodyStaysDark() {
        BuiltinEmission.Mask m = BuiltinEmission.SEA_PICKLE;
        // 主体侧面读取第 5 到 11 行的全部宽度，顶面、边缘和开口读取第 1 到 5 行中的第 4 到 12 列。
        // 这些位置都不发光。
        for (int col = 0; col < 16; col++) {
            assertEquals(0f, m.factor(texel(col), texel(8)), "body column " + col);
        }
        for (int col = 4; col < 12; col++) {
            assertEquals(0f, m.factor(texel(col), texel(2)), "top face column " + col);
        }
    }

    @Test
    void onlyListedSpritesGetAMask() {
        assertSame(BuiltinEmission.SEA_PICKLE, BuiltinEmission.mask(ResourceIds.withDefaultNamespace("block/sea_pickle")));
        assertNull(BuiltinEmission.mask(ResourceIds.withDefaultNamespace("block/lantern")));
    }

    @Test
    void gainAppliesToLanternsOnly() {
        assertEquals(2.5f, BuiltinEmission.gain(ResourceIds.withDefaultNamespace("block/lantern")));
        assertEquals(2.5f, BuiltinEmission.gain(ResourceIds.withDefaultNamespace("block/soul_lantern")));
        assertEquals(1.0f, BuiltinEmission.gain(ResourceIds.withDefaultNamespace("block/torch")));
    }
}
