/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.HeldItemEffectsRenderer;
import com.nvidia.rtxremix.minecraft.entity.ItemStackCapture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在图层变换出栈之前，以实际物品模型和手持姿态绘制火焰。 */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    @Inject(method = "renderItem", at = @At("RETURN"))
    private static void rtxremix$renderHeldFlame(ItemDisplayContext mode, PoseStack matrices,
            MultiBufferSource vertexConsumers, int light, int overlay, int[] tints, BakedModel model,
            RenderType renderType, ItemStackRenderState.FoilType foil, CallbackInfo ci) {
        ItemStackCapture capture = ItemStackCapture.CURRENT.get();
        if (capture == null) return;
        ItemStack stack = capture.rtxremix$claimEffects();
        if (!stack.isEmpty()) HeldItemEffectsRenderer.render(stack, mode, matrices, vertexConsumers, model);
    }
}
