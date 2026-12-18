/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 按原版混色半径平均生物群系颜色，复用采样坐标。 */
@Mixin(ClientLevel.class)
public abstract class ClientWorldColorMixin {

    private static final ThreadLocal<BlockPos.MutableBlockPos> rtxremix$blendPos =
            ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    @WrapOperation(
            method = "calculateBlockTint",
            at = @At(value = "NEW", target = "()Lnet/minecraft/core/BlockPos$MutableBlockPos;"))
    private BlockPos.MutableBlockPos rtxremix$reuseBlendPos(Operation<BlockPos.MutableBlockPos> original) {
        return rtxremix$blendPos.get();
    }
}
