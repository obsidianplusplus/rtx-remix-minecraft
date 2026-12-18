/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextureOverlayShaderTest {

    private static final String POSITION_TEX = "/assets/minecraft/shaders/core/position_tex.fsh";
    private static final Pattern DISCARDS_ZERO_ALPHA = Pattern.compile(
            "if\\s*\\(\\s*color\\.a\\s*==\\s*0\\.0\\s*\\)\\s*\\{?\\s*discard\\s*;");

    /**
     * {@link TextureOverlay} 使用原版 position_tex 着色器绘制 Remix 输出。
     * 它依靠着色器跳过 alpha 为零的纹素，因为 {@link GlInterop} 用这个值标记 Remix 尚未写入的帧。
     */
    @Test
    void positionTexDiscardsTexelsWithZeroAlpha() throws IOException {
        try (InputStream in = TextureOverlayShaderTest.class.getResourceAsStream(POSITION_TEX)) {
            assertNotNull(in, POSITION_TEX + " is not in the Minecraft client");
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(DISCARDS_ZERO_ALPHA.matcher(source).find(),
                    "position_tex no longer discards texels whose alpha is zero");
        }
    }
}
