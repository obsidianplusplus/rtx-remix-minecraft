/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftNetworking;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(net.minecraft.server.network.ServerCommonPacketListenerImpl.class)
abstract class ServerListenerFabricMixin {
    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    private void rtxremix$control(ServerboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (packet.payload() instanceof CopperBeaconUpdatePayload update
                && (Object) this instanceof ServerGamePacketListenerImpl listener) {
            PacketUtils.ensureRunningOnSameThread(packet, listener, listener.getPlayer().serverLevel());
            MinecraftNetworking.handleServerPayload(listener.getPlayer(), update);
            ci.cancel();
        }
    }
}
