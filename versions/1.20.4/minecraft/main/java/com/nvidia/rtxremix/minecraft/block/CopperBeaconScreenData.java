/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

/** 旧版菜单通过位置包绑定客户端方块实体。 */
public record CopperBeaconScreenData(BlockPos pos) {
    public static CopperBeaconScreenData read(FriendlyByteBuf buffer) {
        return new CopperBeaconScreenData(buffer.readBlockPos());
    }

    public void write(FriendlyByteBuf buffer) {
        buffer.writeBlockPos(pos);
    }
}
