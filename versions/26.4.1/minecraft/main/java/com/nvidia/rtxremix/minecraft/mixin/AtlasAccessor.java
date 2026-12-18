/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import java.util.List;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TextureAtlas.class)
public interface AtlasAccessor {
    @Accessor("width") int rtxremix$width();
    @Accessor("height") int rtxremix$height();
    @Accessor("sprites") List<TextureAtlasSprite> rtxremix$sprites();
    @Accessor("animatedTexturesStates") List<SpriteContents.AnimationState> rtxremix$animations();
}
