/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.google.common.collect.ImmutableList;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.entity.RecyclingMatrixStack;
import com.nvidia.rtxremix.minecraft.entity.RemixCapturingConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SpriteCoordinateExpander;

/** 复用模型姿态和单立方体迭代器。旧版编译方法分别接收四个颜色通道。 */
@Mixin(ModelPart.class)
public abstract class ModelPartMixin {

    @Shadow public float x;
    @Shadow public float y;
    @Shadow public float z;
    @Shadow public float xRot;
    @Shadow public float yRot;
    @Shadow public float zRot;
    @Shadow public float xScale;
    @Shadow public float yScale;
    @Shadow public float zScale;

    @Inject(
            method = "translateAndRotate(Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void rtxremix$applyPooledRotation(PoseStack matrices, CallbackInfo ci) {
        if (!(matrices instanceof RecyclingMatrixStack recyclingMatrices)) {
            return;
        }

        recyclingMatrices.applyModelPartTransform(
                x, y, z,
                xRot, yRot, zRot,
                xScale, yScale, zScale);
        ci.cancel();
    }

    @WrapOperation(
            method = "compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private Iterator<ModelPart.Cube> rtxremix$reuseSingletonCuboidIterator(
            List<ModelPart.Cube> cuboids,
            Operation<Iterator<ModelPart.Cube>> original,
            PoseStack.Pose entry,
            VertexConsumer vertexConsumer,
            int light,
            int overlay,
            float red, float green, float blue, float alpha) {
        VertexConsumer target = vertexConsumer instanceof SpriteCoordinateExpander wrapped
                ? wrapped.delegate
                : vertexConsumer;

        if (target instanceof RemixCapturingConsumer consumer
                && cuboids.size() == 1
                && cuboids instanceof ImmutableList<?>
                && consumer.isRemixCaptureActive()) {
            Iterator<ModelPart.Cube> iterator =
                    consumer.acquireSingletonCuboidIterator(cuboids.getFirst());
            if (iterator != null) {
                return iterator;
            }
        }
        return original.call(cuboids);
    }
}
