/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.nvidia.rtxremix.fabric.BeaconPositionPayload;
import com.nvidia.rtxremix.fabric.FabricContent;
import com.nvidia.rtxremix.fabric.RtxRemixMod;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPacketListener.class)
abstract class ClientListenerFabricMixin {
    @Shadow private CommandDispatcher<SharedSuggestionProvider> commands;

    @Inject(method = "handleLogin", at = @At("TAIL"))
    private void rtxremix$join(CallbackInfo ci) {
        FabricContent.setOpening(null);
        RtxRemixMod.CLIENT_RUNTIME.onJoin(Minecraft.getInstance());
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void rtxremix$leave(CallbackInfo ci) {
        FabricContent.setOpening(null);
        RtxRemixMod.CLIENT_RUNTIME.onDisconnect();
    }

    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    private void rtxremix$beaconPosition(ClientboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (BeaconPositionPayload.ID.equals(packet.getIdentifier())) {
            net.minecraft.network.protocol.PacketUtils.ensureRunningOnSameThread(
                    packet, (ClientPacketListener) (Object) this, Minecraft.getInstance());
            // 客户端原版 getData 返回副本，读取后立即归还。
            var bytes = packet.getData();
            try {
                FabricContent.setOpening(CopperBeaconScreenData.read(bytes));
            } finally {
                bytes.release();
            }
            ci.cancel();
        }
    }

    // 服务端刷新命令树后重新提供本地补全，实际执行只使用客户端命令树。
    @Inject(method = "handleCommands", at = @At("TAIL"))
    private void rtxremix$registerCommands(CallbackInfo ci) {
        RtxRemixMod.COMMANDS.register(commands);
    }

    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void rtxremix$command(String command, CallbackInfo ci) {
        if (rtxremix$execute(command)) {
            ci.cancel();
        }
    }

    @Inject(method = "sendUnsignedCommand", at = @At("HEAD"), cancellable = true)
    private void rtxremix$unsignedCommand(String command, CallbackInfoReturnable<Boolean> result) {
        if (rtxremix$execute(command)) {
            result.setReturnValue(true);
        }
    }

    @Unique
    private boolean rtxremix$execute(String command) {
        if (!command.equals("rtx") && !command.startsWith("rtx ")) {
            return false;
        }
        var listener = (ClientPacketListener) (Object) this;
        try {
            RtxRemixMod.LOCAL_COMMANDS.execute(command, listener.getSuggestionsProvider());
        } catch (CommandSyntaxException exception) {
            Minecraft.getInstance().gui.getChat().addMessage(
                    Component.literal("RTX 命令格式有误，请检查参数。"));
        }
        return true;
    }
}
