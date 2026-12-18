/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.TypeAndCodec;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ServerboundCustomPayloadPacket.class)
abstract class ServerboundPayloadFabricMixin {
    @ModifyArg(method = "<clinit>", index = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;codec("
                    + "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;"
                    + "Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;"))
    private static List<TypeAndCodec<? super FriendlyByteBuf, ?>> rtxremix$control(
            List<TypeAndCodec<? super FriendlyByteBuf, ?>> codecs) {
        var extended = new ArrayList<>(codecs);
        extended.add(new TypeAndCodec<>(CopperBeaconUpdatePayload.ID,
                CopperBeaconUpdatePayload.CONTROL_CODEC));
        return extended;
    }
}
