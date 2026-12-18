/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.weather;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RainRefractionShaderTest {

    private static final String RAIN_REFRACTION =
            "/assets/rtx-remix-renderer/shaders/core/rain_refraction.fsh";
    private static final Pattern DISCARDS_UNWRITTEN_FRAME = Pattern.compile(
            "vec4\\s+(\\w+)\\s*=\\s*texture\\(\\s*Sampler1\\s*,\\s*screenUv\\s*\\)\\s*;"
                    + "\\s*if\\s*\\(\\s*\\1\\.a\\s*==\\s*0\\.0\\s*\\)\\s*\\{?\\s*discard\\s*;");

    /**
     * 雨滴对绑定到 {@code Sampler1} 的 Remix 图像进行折射采样。
     * alpha 为零表示 Remix 尚未写入该帧，里面仍是上一帧的宿主图像，着色器不得用它绘制。
     */
    @Test
    void rainIsNotDrawnFromAFrameRemixHasNotWritten() throws IOException {
        try (InputStream in = RainRefractionShaderTest.class.getResourceAsStream(RAIN_REFRACTION)) {
            assertNotNull(in, RAIN_REFRACTION + " is not on the classpath");
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(DISCARDS_UNWRITTEN_FRAME.matcher(source).find(),
                    "rain_refraction no longer discards where the Remix image has zero alpha");
        }
    }
}
