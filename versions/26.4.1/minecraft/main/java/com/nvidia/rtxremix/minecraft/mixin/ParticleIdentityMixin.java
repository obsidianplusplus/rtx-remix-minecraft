/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.particle.ParticleOwners;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SingleQuadParticle.class)
abstract class ParticleIdentityMixin implements ParticleOwners.Identity {
    @Unique private ParticleOwners.Slot rtxremix$identity;

    @Override
    public ParticleOwners.Slot rtxremix$slot() {
        if (rtxremix$identity == null) {
            rtxremix$identity = new ParticleOwners.Slot((SingleQuadParticle) (Object) this);
        }
        return rtxremix$identity;
    }
}
