/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.BiomeColorGeneration;
import net.minecraft.world.level.FoliageColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 资源重载会替换树叶颜色表，同时使缓存的生物群系颜色失效。 */
@Mixin(FoliageColor.class)
public abstract class FoliageColorsMixin {
    @Inject(method = "init", at = @At("RETURN"))
    private static void rtxremix$onColormapReplaced(int[] map, CallbackInfo ci) {
        BiomeColorGeneration.invalidate();
    }
}
