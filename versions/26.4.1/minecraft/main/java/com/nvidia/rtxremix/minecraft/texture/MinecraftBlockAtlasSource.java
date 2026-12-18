/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.minecraft.mixin.AtlasAccessor;
import com.nvidia.rtxremix.minecraft.mixin.SpriteAccessor;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 从已缝合的图集取得真实采样范围。图块坐标包含边距，不能直接作为底色的起点。 */
public final class MinecraftBlockAtlasSource implements BlockTextureManager.AtlasSource {
    private List<TextureAtlasSprite> sprites;
    private final List<Animated> animated = new ArrayList<>();
    private Map<Identifier, Resource> variants = Map.of();

    private static AtlasAccessor atlas() {
        return (AtlasAccessor) (Object) Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
    }

    public boolean changed() {
        return sprites != atlas().rtxremix$sprites();
    }

    @Override
    public AtlasData load() {
        AtlasAccessor atlas = atlas();
        int w = atlas.rtxremix$width(), h = atlas.rtxremix$height();
        if (w <= 0 || h <= 0 || atlas.rtxremix$sprites().isEmpty()) {
            throw new IllegalStateException("方块图集尚未就绪");
        }
        sprites = atlas.rtxremix$sprites();
        animated.clear();
        variants = Map.of();
        var states = atlas.rtxremix$animations();
        var data = new ArrayList<SpriteData>(sprites.size());
        byte[] rgba = new byte[Math.multiplyExact(Math.multiplyExact(w, h), 4)];
        int animationIndex = 0;
        for (TextureAtlasSprite sprite : sprites) {
            var contents = sprite.contents();
            NativeImage image = ((SpriteAccessor) (Object) contents).rtxremix$image();
            Identifier id = contents.name();
            int x = Math.round(sprite.getU0() * w), y = Math.round(sprite.getV0() * h);
            int width = contents.width(), height = contents.height();
            int frame = 0;
            if (sprite.isAnimated()) {
                // 原版依照 sprites 的顺序为动画精灵分配状态，重载时会整体替换列表。
                AnimationFrame state = (AnimationFrame) (Object) states.get(animationIndex++);
                frame = state.rtxremix$frame();
                if (frame < 0) frame = contents.getUniqueFrames().getInt(0);
                animated.add(new Animated(id, state, image, x, y, width, height, frame));
            }
            int columns = image.getWidth() / width;
            int sx = frame % columns * width;
            int sy = frame / columns * height;
            BitSet holes = new BitSet();
            for (int row = 0; row < height; row++) {
                for (int col = 0; col < width; col++) {
                    int argb = image.getPixel(sx + col, sy + row);
                    if ((argb >>> 24) == 0) holes.set(row * width + col);
                    writePixel(rgba, ((y + row) * w + x + col) * 4, argb);
                }
            }
            data.add(new SpriteData(id, id.toString(), sprite.getU0(), sprite.getV0(),
                    sprite.getU1(), sprite.getV1(), x, y, width, height, holes, null));
        }
        Map<String, Integer> light = new HashMap<>();
        for (var block : BuiltInRegistries.BLOCK) {
            int power = 0;
            for (var state : block.getStateDefinition().getPossibleStates()) {
                power = Math.max(power, state.getLightEmission());
            }
            if (power > 0) {
                var id = BuiltInRegistries.BLOCK.getKey(block);
                light.put(id.getNamespace() + ":block/" + id.getPath(), power);
            }
        }
        return new AtlasData(w, h, rgba, data, light);
    }

    public static void writePixel(byte[] data, int offset, int argb) {
        data[offset] = (byte) (argb >>> 16);
        data[offset + 1] = (byte) (argb >>> 8);
        data[offset + 2] = (byte) argb;
        data[offset + 3] = (byte) (argb >>> 24);
    }

    @Override
    public void scanVariants() {
        variants = Minecraft.getInstance().getResourceManager().listResources("textures", id -> {
            String p = id.getPath();
            return p.endsWith("_n.png") || p.endsWith("_s.png") || p.endsWith("_sss.png");
        });
    }

    @Override
    public ImageResource loadVariant(Object spriteId, String suffix) {
        Identifier id = (Identifier) spriteId;
        Resource resource = variants.get(id.withPath("textures/" + id.getPath() + suffix + ".png"));
        if (resource == null) return null;
        try (var stream = resource.open()) {
            return new Pixels(NativeImage.read(stream));
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(getClass()).warn("无法读取附加材质 {}{}", id, suffix, e);
            return null;
        }
    }

    private record Pixels(NativeImage image) implements ImageResource {
        @Override public int width() { return image.getWidth(); }
        @Override public int height() { return image.getHeight(); }
        @Override public int color(int x, int y) {
            int argb = image.getPixel(x, y);
            return (argb & 0xff00ff00) | ((argb & 255) << 16) | ((argb >>> 16) & 255);
        }
        @Override public void close() { image.close(); }
    }

    @Override
    public void initializeAnimation(Map<String, AnimatedSpriteMaterialData> data, Map<Object, String> names) {
        AtlasAnimationForwarder.init(data, names, AtlasIds.BLOCKS, MemoryUtil::memByteBuffer);
    }

    public void queueAnimations() {
        if (changed()) return;
        AtlasAnimationForwarder.beginAtlasUpload(AtlasIds.BLOCKS);
        try {
            for (int i = 0; i < animated.size(); i++) animated.get(i).update();
        } finally {
            AtlasAnimationForwarder.endAtlasUpload();
        }
    }

    private static final class Animated {
        final Identifier id;
        final AnimationFrame state;
        final NativeImage image;
        final int x, y, width, height;
        int last;

        Animated(Identifier id, AnimationFrame state, NativeImage image,
                 int x, int y, int width, int height, int first) {
            this.id = id;
            this.state = state;
            this.image = image;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            last = first;
        }

        void update() {
            int next = state.rtxremix$frame();
            if (next < 0 || last == next) return;
            int pitch = image.getWidth() * 4;
            int columns = image.getWidth() / width;
            int sx = next % columns * width, sy = next / columns * height;
            if (sy + height > image.getHeight()) return;
            long ptr = image.getPointer() + (long) sy * pitch + sx * 4L;
            AtlasAnimationForwarder.addPatch(id, x, y, sx, sy, width, height,
                    image.getWidth(), image.getHeight(), ptr, pitch);
            last = next;
        }
    }
}
