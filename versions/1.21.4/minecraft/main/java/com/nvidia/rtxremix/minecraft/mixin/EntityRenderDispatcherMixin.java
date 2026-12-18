/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.entity.RemixVertexConsumerProvider;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.LivingEntity;

/** 第三人称的手持物改由实体渲染状态绘制，持有者只在当前实体的捕获范围内有效。 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @WrapMethod(method = "render(Lnet/minecraft/world/entity/Entity;DDDFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V")
    private <E extends Entity> void rtxremix$render(E entity, double x, double y, double z,
            float tickDelta, PoseStack matrices, MultiBufferSource buffers,
            int light, Operation<Void> original) {
        EntityRenderContext context = EntityRenderContext.get();
        Object previous = context.getHeldItemHolder();
        context.begin(buffers instanceof RemixVertexConsumerProvider);
        try {
            context.setHeldItemHolder(entity instanceof LivingEntity ? entity : null);
            original.call(entity, x, y, z, tickDelta, matrices, buffers, light);
        } finally {
            context.end();
            context.setHeldItemHolder(previous);
        }
    }
}
