/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.fabric.BeaconPositionPayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.TypeAndCodec;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ClientboundCustomPayloadPacket.class)
abstract class ClientboundPayloadFabricMixin {
    // 第一次调用创建游戏阶段编解码器，第二次是登录配置阶段。
    @ModifyArg(method = "<clinit>", index = 1, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;codec("
                    + "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;"
                    + "Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;"))
    private static List<TypeAndCodec<? super RegistryFriendlyByteBuf, ?>> rtxremix$position(
            List<TypeAndCodec<? super RegistryFriendlyByteBuf, ?>> codecs) {
        var extended = new ArrayList<>(codecs);
        extended.add(new TypeAndCodec<>(BeaconPositionPayload.ID, BeaconPositionPayload.CODEC));
        return extended;
    }
}
