/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import net.minecraft.client.particle.AttackSweepParticle;
import net.minecraft.client.particle.HeartParticle;
import net.minecraft.client.particle.NoteParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SmokeParticle;

/** 区分需要特殊着色的原版粒子。 */
public final class ParticleTint {
    public static final float SOOT_GREY = ParticleTintPolicy.SOOT_GREY;

    private ParticleTint() {}

    /** 营火烟雾使用白色顶点和灰色精灵，不使用火焰烟尘的暗色。 */
    public static boolean isSoot(Particle particle) {
        return particle instanceof SmokeParticle;
    }

    /** 原版爱心与愤怒村民共用同一粒子类。按类型识别，资源包替换图案后仍然有效。 */
    static boolean isFeedback(Class<? extends Particle> type) {
        return type == HeartParticle.class || type == AttackSweepParticle.class || type == NoteParticle.class;
    }
}
