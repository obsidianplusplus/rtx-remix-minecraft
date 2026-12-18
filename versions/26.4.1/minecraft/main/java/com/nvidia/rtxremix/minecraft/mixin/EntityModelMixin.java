/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelFeatureRenderer.class)
abstract class EntityModelMixin {
    @Inject(method = "prepareModel", at = @At("HEAD"))
    private void rtxremix$model(ModelFeatureRenderer.Submit<?> node, CallbackInfo ci) {
        EntityCapture26.beginModel(node);
    }

    @Inject(method = "prepareModel", at = @At("RETURN"))
    private void rtxremix$endModel(CallbackInfo ci) {
        EntityCapture26.endModel();
    }
}
