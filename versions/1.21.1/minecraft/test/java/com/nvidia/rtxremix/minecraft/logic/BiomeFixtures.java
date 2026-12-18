/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import java.util.Set;

/** 配置层测试按当前游戏版本的真实生物群系列表校验配置文件。 */
final class BiomeFixtures {
    private BiomeFixtures() {}

    static Set<String> vanillaNames() {
        return MinecraftGameplayFrameContext.vanillaBiomeNames();
    }
}
