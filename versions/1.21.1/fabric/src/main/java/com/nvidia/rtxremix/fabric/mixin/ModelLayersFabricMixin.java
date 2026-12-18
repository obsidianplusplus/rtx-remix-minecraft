/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.google.common.collect.ImmutableMap;
import com.nvidia.rtxremix.minecraft.entity.CopperBeaconBlockEntityRenderer;
import java.util.Map;
import net.minecraft.client.model.geom.LayerDefinitions;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LayerDefinitions.class)
abstract class ModelLayersFabricMixin {
    @Inject(method = "createRoots", at = @At("RETURN"), cancellable = true)
    private static void rtxremix$beaconLayers(
            CallbackInfoReturnable<Map<ModelLayerLocation, LayerDefinition>> result) {
        result.setReturnValue(ImmutableMap.<ModelLayerLocation, LayerDefinition>builder()
                .putAll(result.getReturnValue())
                .put(CopperBeaconBlockEntityRenderer.BODY_MODEL_LAYER,
                        CopperBeaconBlockEntityRenderer.getBodyTexturedModelData())
                .put(CopperBeaconBlockEntityRenderer.LENS_MODEL_LAYER,
                        CopperBeaconBlockEntityRenderer.getLensTexturedModelData())
                .build());
    }
}
