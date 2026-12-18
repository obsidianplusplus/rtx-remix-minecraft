/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证原版文字的绘制先后顺序如何转换为深度。字形单元的透明留白会覆盖相邻字迹，发光文字在字迹下还会叠加多个描边副本。
 * 后绘制的四边形必须位于先绘制的四边形之前，后一文字层也应位于前一层可能容纳的全部内容之前。
 */
class RemixEntitySubmitterTextDepthTest {

    private static final int MAX_QUADS_PER_LAYER = RemixCapturingConsumer.MAX_VERTICES / 4;

    @Test
    void faintNameTagsKeepVertexAlphaWithoutChangingOpaqueGlyphs() {
        assertEquals(EntitySurfaceMode.TRANSLUCENT, RemixEntitySubmitter.glyphSurfaceMode(0x20FFFFFF));
        assertEquals(EntitySurfaceMode.CUTOUT, RemixEntitySubmitter.glyphSurfaceMode(0xFFFFFFFF));
    }

    @Test
    void laterQuadsOfATextLayerSitInFront() {
        float first = RemixEntitySubmitter.surfaceDepth(true, 1, 0);
        float second = RemixEntitySubmitter.surfaceDepth(true, 1, 1);
        float last = RemixEntitySubmitter.surfaceDepth(true, 1, MAX_QUADS_PER_LAYER - 1);

        assertTrue(second > first);
        assertTrue(last > second);
    }

    @Test
    void aLaterTextLayerSitsPastEveryQuadOfTheLayerBelow() {
        float lastOutlineQuad = RemixEntitySubmitter.surfaceDepth(true, 1, MAX_QUADS_PER_LAYER - 1);
        float firstInkQuad = RemixEntitySubmitter.surfaceDepth(true, 2, 0);

        assertTrue(firstInkQuad > lastOutlineQuad);
    }

    @Test
    void aQuadStepSurvivesAdditionToAGlyphCoordinate() {
        // 告示牌文字的像素坐标大致为 -45 到 45。若步长小到被浮点加法舍去，相邻四边形会再次共面。
        float step = RemixEntitySubmitter.surfaceDepth(true, 0, 1) - RemixEntitySubmitter.surfaceDepth(true, 0, 0);

        assertNotEquals(45f, 45f + step);
    }

    @Test
    void textStaysCloseToItsSurface() {
        // 发光告示牌的字迹位于第二个文字层。两层的总偏移必须远小于告示牌本身约几像素的文字偏移。
        assertTrue(RemixEntitySubmitter.surfaceDepth(true, 2, MAX_QUADS_PER_LAYER - 1) < 2f);
    }

    @Test
    void otherPartsKeepTheirShellOffsetWhateverTheirQuadOrder() {
        assertEquals(RemixEntitySubmitter.surfaceDepth(false, 3, 0),
                RemixEntitySubmitter.surfaceDepth(false, 3, 200));
        assertTrue(RemixEntitySubmitter.surfaceDepth(false, 3, 0)
                > RemixEntitySubmitter.surfaceDepth(false, 2, 0));
    }
}
