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

/** 缓存地图和玩家皮肤等动态纹理的像素。字形页持续增量更新，单独保留可写镜像。 */
public final class DynamicTextureCache {

    public record Pixels(byte[] data, int width, int height, long version) {}

    private static final int DEFAULT_MAX_CACHE_ENTRIES = 256;
    private static final int MAX_CACHE_ENTRIES = Math.max(32,
            Integer.getInteger("rtxremix.dynamicTextureCache.maxEntries", DEFAULT_MAX_CACHE_ENTRIES));

    /** 按最近访问顺序保存已完成的纹理快照。 */
    private static final Map<ResourceLocation, Pixels> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true));

    /** 按纹理标识索引字形页，与静态快照分开保存。 */
    private static final Map<ResourceLocation, GlyphPageMirror> GLYPH_PAGES =
            Collections.synchronizedMap(new HashMap<>());

    /** 由纹理对象反查标识，供上传钩子更新对应的像素。 */
    private static final Map<AbstractTexture, ResourceLocation> TEXTURE_IDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static long nextVersion = 1L;

    // 纹理管理器注册回调。

    /** 记录即将注册的纹理标识；图像可用时立即采集像素。 */
    public static void onRegisterTexture(ResourceLocation id, AbstractTexture texture, NativeImage imageOrNull) {
        TEXTURE_IDS.put(texture, id);
        if (imageOrNull != null) {
            // 披风和已下载的皮肤在注册时已有像素。
            store(id, extractPixels(imageOrNull));
        }
    }

    /** 用字体管理器分配的纹理标识注册字形页镜像。 */
    public static void onRegisterGlyphPage(ResourceLocation id, GlyphPageMirror page) {
        GLYPH_PAGES.put(id, page);
    }

    // 纹理上传回调。

    /** 在上传时采集像素，此时图像已就绪。 */
    public static boolean captureFromUpload(AbstractTexture texture, NativeImage image) {
        ResourceLocation id = TEXTURE_IDS.get(texture);
        if (id == null) return false;
        store(id, extractPixels(image));
        return true;
    }

    /** 超过此容量后清理已释放纹理对应的快照。 */
    static int capacity() {
        return MAX_CACHE_ENTRIES;
    }

    // 公共查询接口。

    /** 返回最新快照或字形页像素，未捕获则返回空值。 */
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

    /** 仅清理已释放的纹理，保留活动纹理与字形页。 */
    public static void clear() {
        Set<ResourceLocation> liveIds = liveTextureIds();
        synchronized (CACHE) {
            CACHE.keySet().retainAll(liveIds);
        }
    }

    // 内部缓存维护。

    /** 保存快照，超过容量后只清理已释放的纹理，避免丢失仅上传一次的皮肤。 */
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
                int abgr = net.minecraft.util.ARGB.toABGR(image.getPixel(x, y));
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
