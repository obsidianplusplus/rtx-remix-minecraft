/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.RemixRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 由 Remix 负责呈现时，将原版帧结束处的缓冲区交换交给运行时。 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {

    @Redirect(
        method = "flipFrame",
        at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", remap = false),
        remap = false
    )
    private static void rtxremix$redirectSwapBuffers(long window) {
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer != null && renderer.isInitialized()) {
            renderer.presentHostFrame();
        } else {
            GLFW.glfwSwapBuffers(window);
        }
    }
}
