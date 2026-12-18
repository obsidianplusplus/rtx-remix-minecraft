/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.texture.DynamicTextureCache;
import com.nvidia.rtxremix.minecraft.texture.GlyphPageMirror;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 玩家皮肤下载后同样以动态纹理注册。字形页在首次上传前建立镜像。 */
@Mixin(TextureManager.class)
public class TextureManagerMixin {

    @Inject(method = "register(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V", at = @At("HEAD"))
    private void rtxremix$onRegisterTexture(ResourceLocation id, AbstractTexture texture, CallbackInfo ci) {
        if (texture instanceof DynamicTexture nib) {
            DynamicTextureCache.onRegisterTexture(id, texture, nib.getPixels());
        } else if (texture instanceof GlyphPageMirror.Owner page) {
            DynamicTextureCache.onRegisterGlyphPage(id, page.rtxremix$glyphPageMirror());
        }
    }
}
