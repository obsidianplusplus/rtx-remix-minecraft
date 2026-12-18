/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.benchmark;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** 通过当前游戏版本的原版流程载入基准测试世界，保留原版的备份确认和取消行为。 */
final class MinecraftWorldOpen {
    private MinecraftWorldOpen() {}

    static void open(Minecraft client, String name, Runnable cancelled) {
        // 旧版只接受取消时返回的父界面，恢复原界面之前先清除挂起的基准测试。
        Screen previous = client.screen;
        client.createWorldOpenFlows().loadLevel(new Screen(Component.empty()) {
            @Override
            protected void init() {
                cancelled.run();
                client.setScreen(previous);
            }
        }, name);
    }
}
