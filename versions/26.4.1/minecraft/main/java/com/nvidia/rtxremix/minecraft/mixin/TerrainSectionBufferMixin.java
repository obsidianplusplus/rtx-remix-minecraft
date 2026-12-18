/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.nvidia.rtxremix.minecraft.terrain.TerrainSectionCapture;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionBufferBuilder.class)
abstract class TerrainSectionBufferMixin {
    @Shadow @Final private ChunkSectionLayer layer;

    /** 在原版把位置压缩到 8 位、把着色和照明打包之前保留模型和生物群系染色。 */
    @Inject(method = "addQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
            at = @At("HEAD"))
    private void rtxremix$model(float x, float y, float z, BakedQuad quad, QuadInstance instance, CallbackInfo ci) {
        TerrainSectionCapture.quad(x, y, z, quad, instance.getColor(), layer, false);
    }

    @Inject(method = "addFluidQuad", at = @At("HEAD"))
    private void rtxremix$fluid(float x, float y, float z, BakedQuad quad,
                               int color, int brightness, int lightCoords, CallbackInfo ci) {
        TerrainSectionCapture.quad(x, y, z, quad, color, layer, true);
    }
}
