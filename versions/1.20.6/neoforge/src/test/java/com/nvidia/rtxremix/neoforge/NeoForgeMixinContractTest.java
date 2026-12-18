/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.neoforge;

import com.nvidia.rtxremix.minecraft.MixinContractAssertions;
import org.junit.jupiter.api.Test;

/** 按当前 NeoForge 补丁后的游戏类检查三组必需的注入点。 */
class NeoForgeMixinContractTest {
    @Test
    void requiredSelectorsResolveAgainstNeoForgeProductionClasses() throws Exception {
        MixinContractAssertions.assertRequiredSelectorsResolve(
                getClass(),
                "NeoForge",
                "rtx-remix-renderer.mixins.json",
                "rtx-remix-renderer.vanilla-section.mixins.json",
                "rtx-remix-renderer.neoforge.mixins.json");
    }
}
