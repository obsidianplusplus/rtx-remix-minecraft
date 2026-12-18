/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 读取原版已经计算好的动画支点，不重复执行模型动画或取消原版绘制。 */
@Mixin(ModelPart.Cube.class)
abstract class EntityCubeMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void rtxremix$cube(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay,
                               int color, CallbackInfo ci) {
        EntityCapture26.cube((ModelPart.Cube) (Object) this, pose, color, overlay);
    }
}
