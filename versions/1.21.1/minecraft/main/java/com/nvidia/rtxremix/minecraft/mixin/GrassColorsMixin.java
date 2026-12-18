/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.BiomeColorGeneration;
import net.minecraft.world.level.GrassColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 替换草地颜色表后使缓存的生物群系草色失效。 */
@Mixin(GrassColor.class)
public abstract class GrassColorsMixin {
    @Inject(method = "init", at = @At("RETURN"))
    private static void rtxremix$onColormapReplaced(int[] map, CallbackInfo ci) {
        BiomeColorGeneration.invalidate();
    }
}
