/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.nvidia.rtxremix.minecraft.particle.ParticleCapture26;
import com.nvidia.rtxremix.minecraft.particle.ParticleOwners;
import java.util.Map;
import net.minecraft.client.particle.SingleQuadParticle.Layer;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState.ParticleConsumer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(QuadParticleRenderState.class)
abstract class ParticleStateMixin implements ParticleOwners.Frame {
    @Shadow @Final private Map<Layer, ?> particles;
    @Unique private final ParticleOwners rtxremix$owners = new ParticleOwners();

    @Override
    public ParticleOwners rtxremix$owners() {
        return rtxremix$owners;
    }

    @Override
    public void rtxremix$visit(Layer layer, ParticleConsumer consumer) {
        ((ParticleStorageAccessor) particles.get(layer)).rtxremix$forEachParticle(consumer);
    }

    @Inject(method = "add", at = @At("RETURN"))
    private void rtxremix$track(CallbackInfo ci, @Local(argsOnly = true) Layer layer) {
        if (ParticleCapture26.collecting()) rtxremix$owners.record(layer);
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void rtxremix$reset(CallbackInfo ci) {
        rtxremix$owners.clear();
    }
}
