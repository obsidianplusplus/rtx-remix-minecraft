/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.particle.AttackSweepParticle;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.particle.HeartParticle;
import net.minecraft.client.particle.NoteParticle;
import net.minecraft.client.particle.SmokeParticle;
import org.junit.jupiter.api.Test;

class ParticleTintTest {

    @Test
    void feedbackEffectsAreSeparatedFromSceneLitParticles() {
        assertTrue(ParticleTint.isFeedback(HeartParticle.class));
        assertTrue(ParticleTint.isFeedback(AttackSweepParticle.class));
        assertTrue(ParticleTint.isFeedback(NoteParticle.class));
        assertFalse(ParticleTint.isFeedback(SmokeParticle.class));
        assertFalse(ParticleTint.isFeedback(FlameParticle.class));
    }
}
