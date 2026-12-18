/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证决定提交器如何处理各图层部件的两项分类。
 *
 * <p>表面模式决定图层使用的材质。是否逐帧流式提交决定哪些图层绕过网格池。
 * 误判为流式会逐帧重建本可共享的网格，漏判则会把内容从不重复的网格存入池中，留下大量无效条目。
 * {@code RenderLayer} 的静态初始化会访问着色器程序，因此这里不构造实例，直接测试两个纯分类函数。
 */
class RenderLayerUtilsTest {

    @ParameterizedTest
    @CsvSource({
            "false, false, false, true, false, true, CUTOUT",
            "false, false, false, true, false, false, TRANSLUCENT",
            "true, false, false, true, false, true, EMISSIVE",
            "false, false, true, false, false, false, EMISSIVE",
            "false, false, false, false, true, false, OPAQUE",
            // 信标光束的半透明光晕需要混合，不透明核心则保持实心。
            "false, true, false, true, false, false, EMISSIVE",
            "false, true, false, false, false, false, EMISSIVE_CUTOUT"
    })
    void surfaceModeFollowsProgramAndTransparencyPrecedence(
            boolean emissiveProgram, boolean beaconBeamProgram, boolean additiveTransparency,
            boolean translucentTransparency, boolean solidProgram,
            boolean textProgram, EntitySurfaceMode expected) {
        assertEquals(expected, RenderLayerUtils.classifySurfaceMode(
                emissiveProgram, beaconBeamProgram, additiveTransparency, translucentTransparency,
                solidProgram, textProgram));
    }

    @ParameterizedTest
    @CsvSource({
            "TRIANGLE_STRIP, false, true",
            "QUADS, true, true",
            "TRIANGLE_STRIP, true, true",
            "QUADS, false, false"
    })
    void stripsAndBeaconBeamsAreStreamedPerFrame(
            EntityTopology topology, boolean beaconBeamProgram, boolean expected) {
        assertEquals(expected, RenderLayerUtils.classifyStreamedPerFrame(topology, beaconBeamProgram));
    }
}
