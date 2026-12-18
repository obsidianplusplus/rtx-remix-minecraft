/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import net.minecraft.resources.ResourceLocation;

/** 内置方块光源规则的统一标识。 */
final class BlockLightRuleIds {

    private BlockLightRuleIds() {}

    static ResourceLocation builtIn(String path) {
        return BlockLightRuleManager.id("rtxremix", path + ".json");
    }
}
