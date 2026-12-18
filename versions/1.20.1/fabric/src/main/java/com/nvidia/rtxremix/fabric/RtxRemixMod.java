/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.nvidia.rtxremix.minecraft.MinecraftClientRuntime;
import com.nvidia.rtxremix.minecraft.MinecraftNetworking;
import com.nvidia.rtxremix.minecraft.MinecraftParticleHooks;
import com.nvidia.rtxremix.minecraft.MinecraftTerrainHooks;
import com.nvidia.rtxremix.minecraft.RtxClientCommands;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenHandler;
import com.nvidia.rtxremix.minecraft.entity.CopperBeaconBlockEntityRenderer;
import com.nvidia.rtxremix.minecraft.particle.rapids.WaterRapidParticleSpawner;
import com.nvidia.rtxremix.minecraft.screen.CopperBeaconScreen;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;

/** 客户端入口只安装平台服务，原版生命周期由各个注入点转发。 */
public final class RtxRemixMod implements ClientModInitializer {
    public static final MinecraftClientRuntime CLIENT_RUNTIME = new MinecraftClientRuntime();
    public static final KeyMapping HELD_LIGHTS = MinecraftClientRuntime.createToggleHeldLightsKey();
    public static final KeyMapping TOGGLE_RTX = MinecraftClientRuntime.createToggleRtxKey();
    public static final RtxClientCommands<SharedSuggestionProvider> COMMANDS =
            new RtxClientCommands<>(CLIENT_RUNTIME, new RtxClientCommands.SourceAdapter<>() {
                @Override
                public void feedback(SharedSuggestionProvider source, Component message) {
                    Minecraft.getInstance().gui.getChat().addMessage(message);
                }

                @Override
                public LocalPlayer player(SharedSuggestionProvider source) {
                    return Minecraft.getInstance().player;
                }
            });

    public static final CommandDispatcher<SharedSuggestionProvider> LOCAL_COMMANDS =
            new CommandDispatcher<>();

    @Override
    public void onInitializeClient() {
        CLIENT_RUNTIME.bootstrap();
        COMMANDS.register(LOCAL_COMMANDS);
        MinecraftTerrainHooks.install(new FabricTerrainHooks());
        MinecraftParticleHooks.install(WaterRapidParticleSpawner::spawnRandomDisplayParticles);
        MinecraftNetworking.installClientSender(payload -> {
            var client = Minecraft.getInstance();
            if (client.player != null
                    && client.player.containerMenu instanceof CopperBeaconScreenHandler menu
                    && menu.containerId == payload.syncId()) {
                var bytes = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer(16));
                payload.write(bytes);
                client.player.connection.send(new ServerboundCustomPayloadPacket(
                        com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload.ID, bytes));
            }
        });

        KeyMapping.CATEGORY_SORT_ORDER.putIfAbsent(
                HELD_LIGHTS.getCategory(), KeyMapping.CATEGORY_SORT_ORDER.size() + 1);
        BlockEntityRenderers.register(CopperBeaconBlockEntity.TYPE, CopperBeaconBlockEntityRenderer::new);
        MenuScreens.register(CopperBeaconScreenHandler.TYPE, CopperBeaconScreen::new);
        CLIENT_RUNTIME.finishSetup();
    }
}
