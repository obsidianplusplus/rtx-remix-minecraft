/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.minecraft.particle.ParticleCapture26;
import com.nvidia.rtxremix.minecraft.particle.ParticleOwners;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(QuadParticleGroup.class)
abstract class ParticleGroupMixin {
    /** 一个粒子可以生成多个朝向不同的四边形，每个四边形均保留独立的网格槽。 */
    @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/SingleQuadParticle;extract(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lnet/minecraft/client/Camera;F)V"))
    private void rtxremix$identify(SingleQuadParticle particle, QuadParticleRenderState frame,
                                   Camera camera, float delta, Operation<Void> original) {
        if (!ParticleCapture26.collecting()) {
            original.call(particle, frame, camera, delta);
            return;
        }
        ParticleOwners owners = ((ParticleOwners.Frame) frame).rtxremix$owners();
        owners.enter(((ParticleOwners.Identity) particle).rtxremix$slot());
        try {
            original.call(particle, frame, camera, delta);
        } finally {
            owners.enter(null);
        }
    }
}
