/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.Platform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** RenderPearl 显式请求 3.3，驱动即使支持计算着色器也会只提供 3.3 上下文。 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice", remap = false)
abstract class GraphicsGlContextMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_CreateContext(J)J"))
    private long rtxremix$createContext(long window) {
        if (Platform.get() == Platform.WINDOWS) {
            // 只升级设备自己的上下文，后续窗口和不支持 4.4 的设备保留原版默认值。
            try {
                if (SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 4)
                        && SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 4)) {
                    long context = SDLVideo.SDL_GL_CreateContext(window);
                    if (context != 0L) return context;
                }
            } finally {
                SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 3);
                SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 3);
            }
        }
        return SDLVideo.SDL_GL_CreateContext(window);
    }
}
