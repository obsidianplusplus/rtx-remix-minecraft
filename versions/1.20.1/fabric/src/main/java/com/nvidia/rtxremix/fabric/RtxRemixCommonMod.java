/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.MinecraftMenus;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import net.fabricmc.api.ModInitializer;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;

/** 两端共用的入口不加载任何客户端类。注册表在此入口执行前已经冻结。 */
public final class RtxRemixCommonMod implements ModInitializer {
    public static final String MOD_ID = "rtx-remix-renderer";

    @Override
    public void onInitialize() {
        MinecraftPlatform.install(new FabricPlatformServices());
        MinecraftMenus.install((player, beacon) -> {
            // 与原版的打开菜单包走同一条有序连接，保证先绑定位置，再构造客户端菜单。
            var bytes = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer(8));
            new BeaconPositionPayload(beacon.getBlockPos()).write(bytes);
            player.connection.send(new ClientboundCustomPayloadPacket(BeaconPositionPayload.ID, bytes));
            player.openMenu(beacon);
        });
    }
}
