/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** 只在客户端定位模组包与游戏目录，图形初始化留到窗口和渲染设备就绪后。 */
public final class RtxRemixClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        var loader = FabricLoader.getInstance();
        var mod = loader.getModContainer("rtx-remix-renderer").orElseThrow();
        MinecraftRuntime.install(loader.getGameDir(), mod.findPath("native").orElse(null),
                mod.getMetadata().getVersion().getFriendlyString(), "fabric");
    }
}
