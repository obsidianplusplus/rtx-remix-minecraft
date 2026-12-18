/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.particle.rapids.RapidFoamDotParticle;
import com.nvidia.rtxremix.minecraft.particle.rapids.RapidFoamParticle;
import com.nvidia.rtxremix.minecraft.particle.rapids.RapidFoamParticles;
import com.nvidia.rtxremix.minecraft.particle.rapids.RapidMistParticle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineFabricMixin {
    @Inject(method = "registerProviders", at = @At("TAIL"))
    private void rtxremix$particles(CallbackInfo ci) {
        var engine = (ParticleEngine) (Object) this;
        engine.register(RapidFoamParticles.RAPID_FOAM, RapidFoamParticle.Factory::new);
        engine.register(RapidFoamParticles.RAPID_FOAM_DOT, RapidFoamDotParticle.Factory::new);
        engine.register(RapidFoamParticles.RAPID_MIST, RapidMistParticle.Factory::new);
    }
}
