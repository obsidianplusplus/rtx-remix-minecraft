/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.renderpearl.backend.opengl.GlSurface;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 保留 FrontendGpuSurface 对获取、复制和释放图像的检查。只有 Remix 成功呈现后，
 * 才跳过 OpenGL 后端最后的 SDL_GL_SwapWindow，避免两个交换链同时刷新窗口。
 */
@Mixin(value = GlSurface.class, remap = false)
abstract class GraphicsGlSurfaceMixin {
    @Inject(method = "present()V", at = @At("HEAD"), cancellable = true)
    private void rtxremix$present(CallbackInfo ci) {
        if (MinecraftRuntime.present()) ci.cancel();
    }
}
