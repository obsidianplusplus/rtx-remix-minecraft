/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 通过光照引擎使用的区块提供器识别客户端和集成服务端。 */
@Mixin(LightEngine.class)
public interface ChunkLightProviderAccessor {
    @Accessor("storage")
    LayerLightSectionStorage<?> rtxremix$getLightStorage();
}
