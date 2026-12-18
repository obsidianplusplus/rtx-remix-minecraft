/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRenderAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.fabric.RtxRemixMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererFabricMixin {
    @Inject(method = "renderHitOutline", at = @At("HEAD"))
    private void rtxremix$outline(PoseStack pose, VertexConsumer vertices, Entity entity,
            double x, double y, double z, BlockPos pos, BlockState state, int color, CallbackInfo ci) {
        var client = Minecraft.getInstance();
        RtxRemixMod.CLIENT_RUNTIME.captureBlockOutline(
                client.level, pos, state, entity, client.gameRenderer.getMainCamera(),
                MinecraftRenderAccess.partialTick(client, true));
    }
}
