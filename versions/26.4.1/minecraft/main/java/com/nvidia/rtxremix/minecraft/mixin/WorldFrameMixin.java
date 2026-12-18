/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class WorldFrameMixin {
    @org.spongepowered.asm.mixin.injection.ModifyArg(method = "renderLevel",
            at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;mul(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;"), index = 0)
    private org.joml.Matrix4fc rtxremix$cameraEffects(org.joml.Matrix4fc effects) {
        MinecraftRuntime.cameraEffects(effects);
        return effects;
    }

    // 保留原版遍历和后处理，在界面开始绘制之前合成路径追踪结果。
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V", shift = At.Shift.AFTER))
    private void rtxremix$world(CallbackInfo ci) {
        MinecraftRuntime.render((GameRenderer) (Object) this);
    }
}
