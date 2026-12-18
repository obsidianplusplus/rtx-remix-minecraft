/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** 缓存地图、玩家皮肤等动态纹理的像素。字形图集逐次局部上传，需另行维护完整镜像。 */
public final class DynamicTextureCache {

    public record Pixels(byte[] data, int width, int height, long version) {}

    private static final int DEFAULT_MAX_CACHE_ENTRIES = 256;
    private static final int MAX_CACHE_ENTRIES = Math.max(32,
            Integer.getInteger("rtxremix.dynamicTextureCache.maxEntries", DEFAULT_MAX_CACHE_ENTRIES));

    /** 按纹理标识保存已完成的像素快照，依访问次序排列。 */
    private static final Map<ResourceLocation, Pixels> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true));

    /** 按纹理标识记录字形页镜像，保留增量上传的历史内容。 */
    private static final Map<ResourceLocation, GlyphPageMirror> GLYPH_PAGES =
            Collections.synchronizedMap(new HashMap<>());

    /** 建立纹理对象到标识的映射，以便上传钩子找到对应缓存。 */
    private static final Map<AbstractTexture, ResourceLocation> TEXTURE_IDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static long nextVersion = 1L;

    // 由纹理管理器混入调用。

    /** 纹理注册前记录其标识，供稍后的上传过程使用。 */
    public static void onRegisterTexture(ResourceLocation id, AbstractTexture texture, NativeImage imageOrNull) {
        TEXTURE_IDS.put(texture, id);
        if (imageOrNull != null) {
            // 披风等同步路径在注册时可能已经提供图像。
            store(id, extractPixels(imageOrNull));
        }
    }

    /** 为字形页注册与纹理标识关联的镜像。 */
    public static void onRegisterGlyphPage(ResourceLocation id, GlyphPageMirror page) {
        GLYPH_PAGES.put(id, page);
    }

    // 由纹理上传阶段的混入调用。

    /** 在原始图像仍可读取时复制像素，避免上传后图像被释放。 */
    public static boolean captureFromUpload(AbstractTexture texture, NativeImage image) {
        ResourceLocation id = TEXTURE_IDS.get(texture);
        if (id == null) return false;
        store(id, extractPixels(image));
        return true;
    }

    /** 快照数超过此阈值时，清理已释放纹理对应的快照。 */
    static int capacity() {
        return MAX_CACHE_ENTRIES;
    }

    // 对外查询接口。

    /** 返回动态纹理快照或字形页的当前像素。 */
    public static Pixels get(ResourceLocation id) {
        Pixels snapshot = CACHE.get(id);
        if (snapshot != null) {
            return snapshot;
        }
        GlyphPageMirror page = GLYPH_PAGES.get(id);
        return page == null
                ? null
                : new Pixels(page.data(), GlyphPageMirror.PAGE_SIZE, GlyphPageMirror.PAGE_SIZE,
                        page.version());
    }

    public static boolean isGlyphPage(ResourceLocation id) {
        return GLYPH_PAGES.containsKey(id);
    }

    /** 只清理已释放纹理的快照，保留仍在注册表中的纹理。 */
    public static void clear() {
        Set<ResourceLocation> liveIds = liveTextureIds();
        synchronized (CACHE) {
            CACHE.keySet().retainAll(liveIds);
        }
    }

    // 内部维护方法。

    /** 保存新快照。超出容量时检查并清理已经失效的条目。 */
    private static void store(ResourceLocation id, Pixels pixels) {
        CACHE.put(id, pixels);
        if (CACHE.size() <= MAX_CACHE_ENTRIES) {
            return;
        }
        Set<ResourceLocation> liveIds = liveTextureIds();
        synchronized (CACHE) {
            Iterator<ResourceLocation> snapshots = CACHE.keySet().iterator();
            while (CACHE.size() > MAX_CACHE_ENTRIES && snapshots.hasNext()) {
                if (!liveIds.contains(snapshots.next())) {
                    snapshots.remove();
                }
            }
        }
    }

    private static Set<ResourceLocation> liveTextureIds() {
        Set<ResourceLocation> liveIds = new HashSet<>();
        synchronized (TEXTURE_IDS) {
            for (var entry : TEXTURE_IDS.entrySet()) {
                if (!(entry.getKey() instanceof DynamicTexture texture)
                        || texture.getPixels() != null) {
                    liveIds.add(entry.getValue());
                }
            }
        }
        return liveIds;
    }

    private static Pixels extractPixels(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int abgr = image.getPixelRGBA(x, y);
                int idx = (y * w + x) * 4;
                out[idx]     = (byte)  (abgr         & 0xFF);
                out[idx + 1] = (byte) ((abgr >>  8)  & 0xFF);
                out[idx + 2] = (byte) ((abgr >> 16)  & 0xFF);
                out[idx + 3] = (byte) ((abgr >> 24)  & 0xFF);
            }
        }
        return new Pixels(out, w, h, allocateVersion());
    }

    private static synchronized long allocateVersion() {
        return nextVersion++;
    }

    private DynamicTextureCache() {}
}
