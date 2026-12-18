/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CaptureVertexInputTest {
    @Test
    void normalCanPrecedeUvAndDefaultColorEndsWithTheBatch() {
        var captured = new RemixCapturingConsumer(null, true);
        VertexConsumer input = captured;
        input.defaultColor(0x11, 0x22, 0x33, 255);
        input.vertex(0, 1, 2).normal(0, 1, 0).uv(0.25f, 0.75f);
        assertEquals(0, captured.getVertexCount());
        input.endVertex();
        assertEquals(1, captured.getVertexCount());
        assertEquals(0xff112233, captured.getColors()[0]);
        assertEquals(0.25f, captured.getTu()[0]);
        assertEquals(0.75f, captured.getTv()[0]);
        input.unsetDefaultColor();
        input.vertex(0, 0, 0).endVertex();
        assertEquals(2, captured.getVertexCount());
        assertEquals(0xffffffff, captured.getColors()[1]);
    }
}
