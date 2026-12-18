/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.sky.WorldRendererStarAccess;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.renderer.SkyRenderer;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 在原版创建静态星空缓冲区时保留同一组星体位置。 */
@Mixin(SkyRenderer.class)
abstract class SkyRendererMixin implements WorldRendererStarAccess {
    @Unique private FloatArrayList rtxremix$stars;

    @Redirect(method = "buildStars", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;addVertex(Lorg/joml/Vector3f;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer rtxremix$star(VertexConsumer target, Vector3f position) {
        if (rtxremix$stars == null) {
            rtxremix$stars = new FloatArrayList();
        }
        rtxremix$stars.add(position.x);
        rtxremix$stars.add(position.y);
        rtxremix$stars.add(position.z);
        return target.addVertex(position);
    }

    @Override
    public float[] rtxremix$copyStarVertices() {
        return rtxremix$stars == null ? new float[0] : rtxremix$stars.toFloatArray();
    }
}
