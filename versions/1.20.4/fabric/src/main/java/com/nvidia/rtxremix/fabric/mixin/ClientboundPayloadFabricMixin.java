/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.fabric.BeaconPositionPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientboundCustomPayloadPacket.class)
abstract class ClientboundPayloadFabricMixin {
    @Inject(method = "readPayload", at = @At("HEAD"), cancellable = true)
    private static void rtxremix$decode(ResourceLocation id, FriendlyByteBuf buffer,
                                        CallbackInfoReturnable<CustomPacketPayload> result) {
        if (BeaconPositionPayload.ID.equals(id)) {
            result.setReturnValue(BeaconPositionPayload.read(buffer));
        }
    }
}
