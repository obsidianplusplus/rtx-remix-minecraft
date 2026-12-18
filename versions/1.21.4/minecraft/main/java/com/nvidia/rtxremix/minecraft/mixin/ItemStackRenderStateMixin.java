/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.BlockItemLayer;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.entity.HeldItemEffectsRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import com.nvidia.rtxremix.minecraft.entity.ItemStackCapture;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 渲染每层物品时沿用同一方块材质与熄灭状态，嵌套渲染完成后恢复外层。 */
@Mixin(ItemStackRenderState.class)
public abstract class ItemStackRenderStateMixin implements ItemStackCapture {
    @Unique private ItemStack rtxremix$stack = ItemStack.EMPTY;
    @Unique private boolean rtxremix$effectsPending;
    @Unique private boolean rtxremix$held;

    @Inject(method = "clear", at = @At("HEAD"))
    private void rtxremix$clearStack(CallbackInfo ci) {
        rtxremix$stack = ItemStack.EMPTY;
    }

    @Override
    public void rtxremix$rememberItem(ItemStack stack, boolean held) {
        rtxremix$held = held;
        rtxremix$stack = stack;
    }

    @Override
    public ItemStack rtxremix$claimEffects() {
        if (!rtxremix$effectsPending) return ItemStack.EMPTY;
        rtxremix$effectsPending = false;
        return rtxremix$stack;
    }

    @WrapMethod(method = "render")
    private void rtxremix$renderItem(PoseStack matrices, MultiBufferSource buffers,
            int light, int overlay, Operation<Void> original) {
        EntityRenderContext context = EntityRenderContext.get();
        if (!context.isRemixPass()) {
            original.call(matrices, buffers, light, overlay);
            return;
        }

        ItemStackCapture enclosing = CURRENT.get();
        boolean pending = rtxremix$effectsPending;
        int layer = context.getBlockItemLayer();
        boolean doused = context.isHeldItemDoused();
        try {
            CURRENT.set(this);
            rtxremix$effectsPending = !rtxremix$stack.isEmpty();
            context.setBlockItemLayer(BlockItemLayer.classify(rtxremix$stack));
            context.setHeldItemDoused(rtxremix$held && HeldItemEffectsRenderer.isDoused(rtxremix$stack));
            original.call(matrices, buffers, light, overlay);
        } finally {
            CURRENT.set(enclosing);
            rtxremix$effectsPending = pending;
            context.setBlockItemLayer(layer);
            context.setHeldItemDoused(doused);
        }
    }
}
