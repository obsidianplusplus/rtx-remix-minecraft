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

/** 保留模型立方体身份和精灵坐标，将旧版浮点颜色打包为实例色。 */
@Mixin(ModelPart.Cube.class)
public class CuboidMixin {

    @Shadow
    @Final
    private ModelPart.Polygon[] polygons;

    @Inject(method = "compile", at = @At("HEAD"), cancellable = true)
    private void rtxremix$onRenderCuboid(PoseStack.Pose entry, VertexConsumer vertexConsumer,
                                          int light, int overlay, float red, float green, float blue, float alpha,
                                          CallbackInfo ci) {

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

        int color = Math.round(alpha * 255) << 24 | Math.round(red * 255) << 16
                | Math.round(green * 255) << 8 | Math.round(blue * 255);
        consumer.acceptCuboid(this.polygons,
                RemixCapturingConsumer.applyEntityOverlay(color, overlay),
                entry.pose(),
                sprite);

        ci.cancel();
    }
}
