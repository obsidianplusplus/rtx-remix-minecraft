/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.minecraft.sky.MinecraftSkyResourceSource;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SkyRenderer.class)
abstract class StarsMixin {
    @ModifyExpressionValue(method = "buildStars", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/MeshData;vertexBuffer()Ljava/nio/ByteBuffer;"))
    private ByteBuffer rtxremix$capture(ByteBuffer data) {
        MinecraftSkyResourceSource.captureStars(data);
        return data;
    }
}
