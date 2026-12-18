/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import net.minecraft.client.Minecraft;

/** 读取游戏的实际渲染距离，作为模组各项剔除距离的上限。 */
public final class ClientViewDistance {

    public static final int FALLBACK_CHUNKS = 12;

    private ClientViewDistance() {}

    public static int chunks() {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.options != null) {
            return client.options.renderDistance().get();
        }
        return FALLBACK_CHUNKS;
    }

    public static double blocks() {
        return chunks() * 16.0;
    }
}
