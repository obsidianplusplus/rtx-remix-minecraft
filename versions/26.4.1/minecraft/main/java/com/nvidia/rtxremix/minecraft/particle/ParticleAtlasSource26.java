/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.minecraft.mixin.AtlasAccessor;
import com.nvidia.rtxremix.minecraft.mixin.SpriteAccessor;
import com.nvidia.rtxremix.minecraft.texture.AnimationFrame;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.ImageResource;
import com.nvidia.rtxremix.minecraft.texture.MinecraftBlockAtlasSource;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager.ParticleAtlasData;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager.ParticleSpriteData;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;

/** 从原版已缝合的粒子或物品图集中读取当前帧，保留图块真实采样坐标。 */
final class ParticleAtlasSource26 implements ParticleAtlasManager.ParticleAtlasSource {
    private final Identifier atlasId;
    private final MinecraftBlockAtlasSource variants = new MinecraftBlockAtlasSource();

    ParticleAtlasSource26(Identifier atlasId) {
        this.atlasId = atlasId;
    }

    @Override
    public ParticleAtlasData load() {
        var atlas = (AtlasAccessor) (Object) Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(atlasId);
        int width = atlas.rtxremix$width(), height = atlas.rtxremix$height();
        if (width < 1 || height < 1 || atlas.rtxremix$sprites().isEmpty()) return null;
        byte[] pixels = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        var sprites = new ArrayList<ParticleSpriteData>(atlas.rtxremix$sprites().size());
        int animation = 0;
        for (var sprite : atlas.rtxremix$sprites()) {
            var contents = sprite.contents();
            NativeImage image = ((SpriteAccessor) (Object) contents).rtxremix$image();
            int x = Math.round(sprite.getU0() * width), y = Math.round(sprite.getV0() * height);
            int w = contents.width(), h = contents.height();
            int frame = 0;
            if (sprite.isAnimated()) {
                var state = (AnimationFrame) (Object) atlas.rtxremix$animations().get(animation++);
                frame = state.rtxremix$frame();
                if (frame < 0) frame = contents.getUniqueFrames().getInt(0);
            }
            int columns = image.getWidth() / w;
            int left = frame % columns * w, top = frame / columns * h;
            for (int row = 0; row < h; row++) {
                for (int col = 0; col < w; col++) {
                    MinecraftBlockAtlasSource.writePixel(pixels, ((y + row) * width + x + col) * 4,
                            image.getPixel(left + col, top + row));
                }
            }
            Identifier id = contents.name();
            if (AtlasIds.PARTICLES.equals(atlasId) && !id.getPath().startsWith("particle/")) {
                id = id.withPrefix("particle/");
            }
            sprites.add(new ParticleSpriteData(id, x, y, w, h));
        }
        return new ParticleAtlasData(width, height, pixels, sprites);
    }

    @Override public void scanVariants() { variants.scanVariants(); }
    @Override public ImageResource loadVariant(Object id, String suffix) { return variants.loadVariant(id, suffix); }
}
