/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.entity.RemixCapturingConsumer;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 拦截模型长方体绘制，将原始几何与骨骼变换分开交给捕获器。 */
@Mixin(ModelPart.Cube.class)
public class CuboidMixin {

    @Shadow
    @Final
    private ModelPart.Polygon[] polygons;

    @Inject(method = "compile", at = @At("HEAD"), cancellable = true)
    private void rtxremix$onRenderCuboid(PoseStack.Pose entry, VertexConsumer vertexConsumer,
                                          int light, int overlay, int color,
                                          CallbackInfo ci) {
        // 箱子、床、旗帜等精灵图集模型会包装消费者，捕获时必须保留图集坐标变换。
        VertexConsumer target = vertexConsumer;
        TextureAtlasSprite sprite = null;
        if (target instanceof SpriteCoordinateExpander wrapped) {
            sprite = wrapped.sprite;
            target = wrapped.delegate;
        }
        if (!(target instanceof RemixCapturingConsumer consumer)) {
            return;
        }

        EntityRenderContext ctx = EntityRenderContext.get();
        if (!ctx.isRemixPass()) {
            return;
        }

        // 由消费者统一登记支点和部件，以保留部件对应的实际变换。
        consumer.acceptCuboid(this.polygons,
                RemixCapturingConsumer.applyEntityOverlay(color, overlay),
                entry.pose(),
                sprite);

        ci.cancel();
    }
}
