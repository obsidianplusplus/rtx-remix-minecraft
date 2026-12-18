/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.minecraft.texture.AnimationFrame;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SpriteContents.AnimationState.class)
abstract class AnimationFrameMixin implements AnimationFrame {
    @Unique private int rtxremix$current = -1;

    @ModifyExpressionValue(method = "tick", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/texture/SpriteContents$FrameInfo;index:I", ordinal = 1))
    private int rtxremix$trackFrame(int value) {
        return rtxremix$current = value;
    }

    @Override
    public int rtxremix$frame() {
        return rtxremix$current;
    }
}
