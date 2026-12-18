/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** 原版打开菜单包不包含方块坐标，位置通过独立的游戏阶段消息发送。 */
public record BeaconPositionPayload(BlockPos pos) implements CustomPacketPayload {
    public static final Type<BeaconPositionPayload> ID =
            new Type<>(FabricContent.id("copper_beacon_position"));
    public static final StreamCodec<RegistryFriendlyByteBuf, BeaconPositionPayload> CODEC =
            CopperBeaconScreenData.PACKET_CODEC.map(
                    data -> new BeaconPositionPayload(data.pos()),
                    payload -> new CopperBeaconScreenData(payload.pos()));

    @Override
    public Type<BeaconPositionPayload> type() {
        return ID;
    }
}
