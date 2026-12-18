/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class EntityHandsMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"))
    private void rtxremix$hands(CameraRenderState camera, PlayerRenderState player, GpuTextureView depth,
                                CallbackInfo ci) {
        EntityCapture26.beginHands(camera, player);
    }

    @Inject(method = "renderItemInHand", at = @At("RETURN"))
    private void rtxremix$endHands(CallbackInfo ci) {
        EntityCapture26.endHands();
    }
}
