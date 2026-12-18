/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.nvidia.rtxremix.minecraft.gl.PixelPackState;
import com.nvidia.rtxremix.minecraft.mixin.GraphicsGlTextureAccessor;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL45C.*;

/** 模型纹理优先读取当前资源包。已缝合的图集和玩家皮肤则从 RenderPearl 的实际纹理读取。 */
final class EntityTextures26 implements EntityTextureSource {
    private final BlockTextureManager blocks;
    private final Map<EntityTextureKey, Dynamic> dynamic = new HashMap<>();
    private final PixelPackState pixelPack = new PixelPackState();
    private long version;

    EntityTextures26(BlockTextureManager blocks) {
        this.blocks = blocks;
    }

    private static Identifier id(EntityTextureKey key) {
        return key.platformKey() instanceof Identifier value ? value
                : Identifier.fromNamespaceAndPath(key.namespace(), key.path());
    }

    private static NativeImage read(Identifier path) {
        var resource = Minecraft.getInstance().getResourceManager().getResource(path);
        if (resource.isEmpty()) return null;
        try (var input = resource.get().open()) {
            return NativeImage.read(input);
        } catch (IOException | RuntimeException exception) {
            LoggerFactory.getLogger(EntityTextures26.class).warn("无法读取实体纹理 {}", path, exception);
            return null;
        }
    }

    private record Pixels(NativeImage image) implements PixelImage {
        @Override public int width() { return image.getWidth(); }
        @Override public int height() { return image.getHeight(); }
        @Override public int color(int x, int y) {
            int argb = image.getPixel(x, y);
            return (argb & 0xff00ff00) | ((argb & 255) << 16) | ((argb >>> 16) & 255);
        }
        @Override public void close() { image.close(); }
    }

    private static Pixels sidecar(Identifier id, String suffix, int width, int height) {
        NativeImage image = read(id.withPath(id.getPath().substring(0, id.getPath().length() - 4) + suffix + ".png"));
        if (image == null) return null;
        if (image.getWidth() == width && image.getHeight() == height) return new Pixels(image);
        image.close();
        return null;
    }

    @Override
    public TextureSnapshot loadTexture(EntityTextureKey key) {
        Identifier id = id(key);
        if (id.getPath().endsWith(".png")) {
            try (NativeImage image = read(id)) {
                if (image != null) {
                    int w = image.getWidth(), h = image.getHeight();
                    byte[] rgba = new byte[Math.multiplyExact(Math.multiplyExact(w, h), 4)];
                    image.getPixelBytes().get(rgba);
                    return new TextureSnapshot(rgba, w, h, sidecar(id, "_n", w, h),
                            sidecar(id, "_s", w, h), sidecar(id, "_sss", w, h));
                }
            }
        }
        dynamic.put(key, new Dynamic());
        return null;
    }

    private static final class Dynamic {
        GpuTexture texture;
        DynamicTextureSnapshot snapshot;
    }

    /** 仅当下载的皮肤更换了纹理对象时才从显存读取，避免每帧等待 GPU。 */
    @Override
    public DynamicTextureSnapshot dynamicTexture(EntityTextureKey key) {
        Dynamic entry = dynamic.get(key);
        if (entry == null) return null;
        var texture = texture(id(key));
        if (texture == null) return null;
        if (entry.texture != texture) {
            byte[] rgba = pixels(texture);
            if (rgba == null) return null;
            entry.texture = texture;
            entry.snapshot = new DynamicTextureSnapshot(rgba, texture.getWidth(0), texture.getHeight(0), ++version);
        }
        return entry.snapshot;
    }

    @Override
    public AtlasSnapshot loadAtlas(EntityTextureKey key) {
        if (!blocks.isInitialized()) return null;
        var texture = texture(id(key));
        if (texture == null) return null;
        byte[] rgba = pixels(texture);
        return rgba == null ? null : new AtlasSnapshot(rgba, texture.getWidth(0), texture.getHeight(0), List.of());
    }

    private static GpuTexture texture(Identifier id) {
        var handle = Minecraft.getInstance().getTextureManager().getTexture(id);
        if (handle == null || handle.textureView() == null) return null;
        var texture = handle.textureView().texture();
        return texture.isClosed() ? null : texture;
    }

    private byte[] pixels(GpuTexture texture) {
        if (!(texture instanceof GraphicsGlTextureAccessor gl) || texture.getDepthOrLayers() != 1) return null;
        int width = texture.getWidth(0), height = texture.getHeight(0);
        int size = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (size <= 0) return null;
        var bytes = MemoryUtil.memAlloc(size);
        try (var ignored = pixelPack.begin(0)) {
            glGetTextureImage(gl.rtxremix$textureId(), 0, GL_RGBA, GL_UNSIGNED_BYTE, bytes);
            if (glGetError() != GL_NO_ERROR) return null;
            byte[] result = new byte[size];
            bytes.get(result);
            return result;
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }

    @Override public boolean isGlyphPage(EntityTextureKey id) { return false; }
    @Override public EndPortalEmissive pollEndPortalEmissive(EntityTextureKey id) { return null; }
    @Override public void invalidateResources() { dynamic.clear(); }
    @Override public void clear() { dynamic.clear(); }
}
