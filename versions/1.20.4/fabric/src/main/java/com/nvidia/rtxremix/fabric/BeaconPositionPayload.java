/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** 原版打开菜单包不包含方块坐标，位置通过独立的游戏阶段消息发送。 */
public record BeaconPositionPayload(BlockPos pos) implements CustomPacketPayload {
    public static final ResourceLocation ID = FabricContent.id("copper_beacon_position");

    public static BeaconPositionPayload read(FriendlyByteBuf buffer) {
        return new BeaconPositionPayload(buffer.readBlockPos());
    }

    @Override
    public void write(FriendlyByteBuf buffer) {
        buffer.writeBlockPos(pos);
    }

    @Override
    public ResourceLocation id() {
        return ID;
    }
}
