/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.level.block.TorchBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取火把的原版火焰粒子类型，让手持火把显示对应的火焰。 */
@Mixin(TorchBlock.class)
public interface TorchBlockAccessor {
    @Accessor("flameParticle")
    ParticleOptions getParticle();
}
