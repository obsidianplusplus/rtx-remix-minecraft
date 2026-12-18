/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import org.junit.jupiter.api.Test;

class ParticleAtlasManagerTest {

    @Test
    void feedbackMaskKeepsOnlyCoverageWithoutChangingSpriteColors() {
        byte[] colors = {1, 2, 3, 0, -1, 32, 8, 127, 8, 9, 10, -1};
        byte[] original = colors.clone();

        assertArrayEquals(new byte[]{0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 0, -1},
                ParticleAtlasManager.feedbackMask(colors));
        assertArrayEquals(original, colors);
    }

    @Test
    void feedbackEmitsTheOriginalAtlasThroughTheParticleAlphaMask() {
        MaterialInfo info = ParticleAtlasManager.feedbackMaterialInfo(17L, 36L);
        assertEquals(17L, info.albedoTexture);
        assertEquals(36L, info.emissiveTexture);
        assertEquals(1f, info.emissiveIntensity);
        assertEquals(0, info.filterMode);
        assertEquals(1, info.opaqueExt.blendType_hasvalue);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA, info.opaqueExt.blendType_value);
        assertEquals(0, info.opaqueExt.useDrawCallAlphaState);
        assertEquals(4, info.opaqueExt.alphaTestType);
        assertEquals(10, info.opaqueExt.alphaReferenceValue);
    }
}
