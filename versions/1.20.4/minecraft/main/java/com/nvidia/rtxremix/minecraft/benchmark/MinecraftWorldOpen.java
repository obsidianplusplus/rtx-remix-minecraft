/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.benchmark;

import net.minecraft.client.Minecraft;

/** 通过当前游戏版本的原版流程载入基准测试世界，保留原版的备份确认和取消行为。 */
final class MinecraftWorldOpen {
    private MinecraftWorldOpen() {}

    static void open(Minecraft client, String name, Runnable cancelled) {
        client.createWorldOpenFlows().checkForBackupAndLoad(name, cancelled);
    }
}
