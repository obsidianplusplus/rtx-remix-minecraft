/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** RenderPearl 的 GlTexture 仅在包内可见。只借用颜色纹理名，纹理仍由游戏持有。 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlTexture", remap = false)
public interface GraphicsGlTextureAccessor {
    @Accessor("id")
    int rtxremix$textureId();
}
