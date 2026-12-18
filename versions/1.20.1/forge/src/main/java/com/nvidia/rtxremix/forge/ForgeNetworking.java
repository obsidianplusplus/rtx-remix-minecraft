/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

import com.nvidia.rtxremix.minecraft.MinecraftNetworking;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload;
import net.minecraft.network.Connection;
import com.nvidia.rtxremix.minecraft.ResourceIds;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/** 保留对原版服务端的兼容性。只有对方也注册了该频道时才发送铜信标更新。 */
public final class ForgeNetworking {
    private static final String PROTOCOL = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceIds.fromNamespaceAndPath(MinecraftPlatform.RESOURCE_NAMESPACE, "main"),
            () -> PROTOCOL,
            NetworkRegistry.acceptMissingOr(PROTOCOL),
            NetworkRegistry.acceptMissingOr(PROTOCOL));

    private ForgeNetworking() {
    }

    public static void register() {
        CHANNEL.messageBuilder(
                        CopperBeaconUpdatePayload.class, 0,
                        NetworkDirection.PLAY_TO_SERVER)
                .encoder(CopperBeaconUpdatePayload::write)
                .decoder(CopperBeaconUpdatePayload::read)
                .consumerMainThread((payload, context) ->
                        MinecraftNetworking.handleServerPayload(
                                context.get().getSender(), payload))
                .add();
    }

    public static void installClientSender(
            java.util.function.Supplier<Connection> connection) {
        MinecraftNetworking.installClientSender(payload -> {
            Connection remote = connection.get();
            if (remote != null && CHANNEL.isRemotePresent(remote)) {
                CHANNEL.sendToServer(payload);
            }
        });
    }
}
