/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.minecraft.texture.DynamicTextureCache;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.HttpTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 下载完成后在皮肤纹理上传时采集原始像素。 */
@Mixin(HttpTexture.class)
public class PlayerSkinTextureMixin {

    @Inject(method = "upload", at = @At("HEAD"))
    private void rtxremix$onUploadTexture(NativeImage image, CallbackInfo ci) {
        if (image == null) return;
        DynamicTextureCache.captureFromUpload((AbstractTexture) (Object) this, image);
    }
}
