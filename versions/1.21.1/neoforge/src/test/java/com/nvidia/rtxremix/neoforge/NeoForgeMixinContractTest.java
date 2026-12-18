/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.neoforge;

import com.nvidia.rtxremix.minecraft.MixinContractAssertions;
import org.junit.jupiter.api.Test;

/** 对照制作分发包时使用的映射类和 NeoForge 补丁，验证必需的 Mixin 选择器。 */
class NeoForgeMixinContractTest {
    @Test
    void requiredSelectorsResolveAgainstNeoForgeProductionClasses() throws Exception {
        MixinContractAssertions.assertRequiredSelectorsResolve(
                getClass(),
                "NeoForge",
                "rtx-remix-renderer.mixins.json",
                "rtx-remix-renderer.neoforge.mixins.json");
    }
}
