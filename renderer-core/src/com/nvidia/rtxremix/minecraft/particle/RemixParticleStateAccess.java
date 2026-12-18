/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

/** 宿主为每个粒子维护的 Remix 状态访问接口。 */
public interface RemixParticleStateAccess {
    Object rtxremix$getParticleBucket();
    void rtxremix$setParticleBucket(Object bucket);
    int rtxremix$getParticleSlot();
    void rtxremix$setParticleSlot(int slot);
}
