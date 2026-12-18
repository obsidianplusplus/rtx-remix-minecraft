/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 逐刻收集动画精灵的上传区域，在呈现前批量提交。每帧按 {@code _n.b} 重建环境遮蔽，
 * 避免后续动画覆盖已调制的底色。同步更新 {@code _s} 中的粗糙度、金属度、次表面散射和
 * 自发光，使这些通道始终与底色保持同一帧。没有配套材质的精灵只更新底色。
 *
 * <p>将全部图集的同帧补丁合并为一次 {@code remixapi_UpdateTextureFromMemory} 调用，
 * 减少跨 JNI 的次数，并使运行时能按每个图集的脏矩形局部重建多级纹理。
 */
public final class AtlasAnimationForwarder {

    private static final Logger LOGGER = LoggerFactory.getLogger(AtlasAnimationForwarder.class);

    // 控制是否允许补丁入队，初始化、清空、暂停、恢复及入队均由渲染线程操作。
    private static volatile boolean active = false;

    private static Thread expectedThread;
    private static final List<PatchRecord> pendingPatches = new ArrayList<>();
    private static final AnimatedSpritePlayback animationPlayback =
            new AnimatedSpritePlayback();
    private static Map<String, AnimatedSpriteMaterialData> labPBRMap;
    private static Map<Object, String> blockAtlasSpriteNames;
    private static Object blockAtlasId;
    private static MemoryAccess memoryAccess;
    private static final ThreadLocal<Object> currentAtlasId = new ThreadLocal<>();

    // 复用 CPU 合成到直接缓冲区之间的临时数组，提前预留常用补丁所需的容量。
    private static final int kInitialScratchBytes = 64 * 64 * 4;
    private static byte[] scratch = new byte[kInitialScratchBytes];

    private static final class PatchRecord {
        final String name;
        final int dstX;
        final int dstY;
        final int srcX;
        final int srcY;
        final int width;
        final int height;
        final int srcImageWidth;
        final int srcImageHeight;
        /**
         * 只读指针指向所属原生图像的第零级像素，仅在本次渲染帧的 {@code flush()} 结束前有效。
         * 期间不得关闭精灵内容或重新拼接图集。资源重载或世界卸载时必须先丢弃所有待处理记录。
         * 捕获与提交都必须在渲染线程执行。若将提交移至其他线程，须在捕获时复制像素数据。
         */
        final long pixelPtr;
        final int rowPitch;

        PatchRecord(String name, int dstX, int dstY, int srcX, int srcY,
                    int width, int height, int srcImageWidth, int srcImageHeight,
                    long pixelPtr, int rowPitch) {
            this.name = name;
            this.dstX = dstX;
            this.dstY = dstY;
            this.srcX = srcX;
            this.srcY = srcY;
            this.width = width;
            this.height = height;
            this.srcImageWidth = srcImageWidth;
            this.srcImageHeight = srcImageHeight;
            this.pixelPtr = pixelPtr;
            this.rowPitch = rowPitch;
        }

        boolean isInterpolatedUpload() {
            return srcX == 0 && srcY == 0 &&
                   srcImageWidth == width && srcImageHeight == height;
        }
    }

    public static void init(
            Map<String, AnimatedSpriteMaterialData> labPBR,
            Map<Object, String> blockAtlasSprites,
            Object atlasId,
            MemoryAccess pixels) {
        labPBRMap = labPBR;
        blockAtlasSpriteNames = new HashMap<>(blockAtlasSprites);
        blockAtlasId = atlasId;
        memoryAccess = pixels;
        pendingPatches.clear();
        animationPlayback.clear();
        expectedThread = null;
        // 所有字段准备好后才开放入队，避免上传钩子读取尚未初始化完整的状态。
        active = true;
        LOGGER.info("AtlasAnimationForwarder initialized ({} LabPBR sprites, {} atlas sprites)",
                    labPBR.size(), blockAtlasSpriteNames.size());
    }

    public static void addPatch(Object spriteId, int dstX, int dstY,
                                int srcX, int srcY, int width, int height,
                                int srcImageWidth, int srcImageHeight,
                                long pixelPtr, int rowPitch) {
        // SDK 不可用、RTX 已关闭或运行时已退出时不再排队，避免保存无效指针。
        if (!active) return;

        if (blockAtlasId == null || !blockAtlasId.equals(currentAtlasId.get())) {
            return;
        }

        Map<Object, String> allowedSprites = blockAtlasSpriteNames;
        String spriteName = allowedSprites == null ? null : allowedSprites.get(spriteId);
        if (spriteName == null) {
            return;
        }

        Thread current = Thread.currentThread();
        if (expectedThread == null) {
            expectedThread = current;
        } else if (current != expectedThread) {
            // 生产环境可能未启用断言，跨线程调用会与渲染线程竞争，因此记录并丢弃。
            LOGGER.error("addPatch called from {} but expected {}; dropping patch",
                         current.getName(), expectedThread.getName());
            return;
        }

        pendingPatches.add(new PatchRecord(spriteName, dstX, dstY, srcX, srcY,
                                           width, height, srcImageWidth, srcImageHeight,
                                           pixelPtr, rowPitch));
    }

    /**
     * 按初始化时缓存的 LabPBR 通道表合成补丁。将底色及已存在的配套图集组成多句柄批次，
     * 只调用一次 {@code remixapi_UpdateTextureFromMemory}。
     *
     * @param api Remix API 句柄
     * @param albedoHandle 必需的底色图集句柄
     * @param emissiveHandle 自发光图集句柄，无此图集时为零
     * @param roughnessHandle 粗糙度图集句柄，无此图集时为零
     * @param metallicHandle 金属度图集句柄，无此图集时为零
     * @param sssHandle 次表面散射图集句柄，无此图集时为零
     */
    public static void flush(RemixAPI api, long albedoHandle, long emissiveHandle,
                             long roughnessHandle, long metallicHandle, long sssHandle) {
        int count = pendingPatches.size();
        if (count == 0 || albedoHandle == 0) {
            return;
        }

        List<ByteBuffer> ownedBuffers = new ArrayList<>(count * 2);

        try {
            TexturePatch[] albedoPatches = new TexturePatch[count];
            List<TexturePatch> roughnessPatches = new ArrayList<>();
            List<TexturePatch> metallicPatches = new ArrayList<>();
            List<TexturePatch> emissivePatches = new ArrayList<>();
            List<TexturePatch> sssPatches = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                PatchRecord p = pendingPatches.get(i);
                AnimatedSpriteMaterialData pbr =
                    (labPBRMap != null) ? labPBRMap.get(p.name) : null;

                final int patchBytes = p.width * p.height * 4;
                final int patchRowBytes = p.width * 4;
                ensureScratch(patchBytes);
                ByteBuffer srcBuf = memoryAccess.view(
                        p.pixelPtr, p.rowPitch * p.height);
                AnimatedSpritePlayback.Sampling labPbrSampling =
                        animationPlayback.resolve(
                                p.name,
                                pbr,
                                p.srcX,
                                p.srcY,
                                p.width,
                                p.height,
                                p.srcImageWidth,
                                p.srcImageHeight);

                // 底色补丁。
                if (pbr != null && pbr.aoTable != null) {
                    LabPBRConverter.applyAOToPatch(
                        scratch, patchRowBytes,
                        srcBuf, p.rowPitch,
                        pbr.aoTable, pbr.aoW, pbr.aoH,
                        labPbrSampling.current.x, labPbrSampling.current.y,
                        p.width, p.height);
                } else {
                    LabPBRConverter.copyAlbedoPatch(
                        scratch, patchRowBytes,
                        srcBuf, p.rowPitch,
                        p.width, p.height);
                }
                ByteBuffer albedoDst = DirectBufferPool.acquire(patchBytes);
                albedoDst.put(scratch, 0, patchBytes);
                albedoDst.flip();
                ownedBuffers.add(albedoDst);

                albedoPatches[i] = createPatch(p, albedoDst, patchRowBytes, TextureFormat.RGBA8_UNORM);

                // _s 的 RGB 分别承载粗糙度来源、金属度来源和次表面散射强度，按各目标图集格式分别写入。
                if (pbr != null && pbr.sRoughnessTable != null && roughnessHandle != 0) {
                    int patchR8Bytes = p.width * p.height;
                    ensureScratch(patchR8Bytes);
                    LabPBRConverter.buildR8Patch(
                        scratch, p.width,
                        pbr.sRoughnessTable, pbr.sW, pbr.sH,
                        labPbrSampling.current.x, labPbrSampling.current.y,
                        labPbrSampling.next.x, labPbrSampling.next.y,
                        labPbrSampling.nextBlend,
                        p.width, p.height);
                    ByteBuffer roughnessDst = DirectBufferPool.acquire(patchR8Bytes);
                    roughnessDst.put(scratch, 0, patchR8Bytes);
                    roughnessDst.flip();
                    ownedBuffers.add(roughnessDst);
                    roughnessPatches.add(createPatch(p, roughnessDst, p.width, TextureFormat.R8_UNORM));
                }

                if (pbr != null && pbr.sMetallicTable != null && metallicHandle != 0) {
                    int patchR8Bytes = p.width * p.height;
                    ensureScratch(patchR8Bytes);
                    LabPBRConverter.buildR8Patch(
                        scratch, p.width,
                        pbr.sMetallicTable, pbr.sW, pbr.sH,
                        labPbrSampling.current.x, labPbrSampling.current.y,
                        labPbrSampling.next.x, labPbrSampling.next.y,
                        labPbrSampling.nextBlend,
                        p.width, p.height);
                    ByteBuffer metallicDst = DirectBufferPool.acquire(patchR8Bytes);
                    metallicDst.put(scratch, 0, patchR8Bytes);
                    metallicDst.flip();
                    ownedBuffers.add(metallicDst);
                    metallicPatches.add(createPatch(p, metallicDst, p.width, TextureFormat.R8_UNORM));
                }

                if (pbr != null && pbr.hasSss && pbr.sSssTable != null && sssHandle != 0) {
                    LabPBRConverter.buildSssPatch(
                        scratch, patchRowBytes,
                        pbr.sSssTable, pbr.sW, pbr.sH,
                        labPbrSampling.current.x, labPbrSampling.current.y,
                        labPbrSampling.next.x, labPbrSampling.next.y,
                        labPbrSampling.nextBlend,
                        p.width, p.height);
                    ByteBuffer sssDst = DirectBufferPool.acquire(patchBytes);
                    sssDst.put(scratch, 0, patchBytes);
                    sssDst.flip();
                    ownedBuffers.add(sssDst);
                    sssPatches.add(createPatch(p, sssDst, patchRowBytes, TextureFormat.RGBA8_UNORM));
                }

                // 自发光优先使用资源包的 _s 透明度通道，没有相应数据时才使用内置掩码。
                if (emissiveHandle == 0) continue;
                final boolean hasLabPBREmissive = pbr != null && pbr.hasPerPixelEmissive;
                BuiltinEmissionPolicy.Mask builtinMask = hasLabPBREmissive
                        ? null
                        : BuiltinEmissionPolicy.mask(p.name);

                // 两种来源都没有则跳过。原版方块亮度只影响投射光，不自动转为表面自发光。
                if (!hasLabPBREmissive && builtinMask == null) continue;

                if (hasLabPBREmissive) {
                    LabPBRConverter.buildEmissivePatch(
                        scratch, patchRowBytes,
                        srcBuf, p.rowPitch,
                        pbr.sAlphaTable, pbr.sW, pbr.sH,
                        labPbrSampling.current.x, labPbrSampling.current.y,
                        labPbrSampling.next.x, labPbrSampling.next.y,
                        labPbrSampling.nextBlend,
                        p.width, p.height,
                        0f);
                } else {
                    // 掩码在精灵自身的纹理坐标中定义，所有动画帧共享。
                    LabPBRConverter.buildEmissiveMaskPatch(
                        scratch, patchRowBytes,
                        srcBuf, p.rowPitch,
                        p.width, p.height, builtinMask);
                }

                ByteBuffer emissiveDst = DirectBufferPool.acquire(patchBytes);
                emissiveDst.put(scratch, 0, patchBytes);
                emissiveDst.flip();
                ownedBuffers.add(emissiveDst);

                emissivePatches.add(createPatch(p, emissiveDst, patchRowBytes, TextureFormat.RGBA8_UNORM));
            }

            // 每帧只提交一个批次。运行时分别处理其中每个纹理句柄，确保五个通道同步更新。
            List<TextureBatchEntry> entries = new ArrayList<>(5);
            addBatchEntry(entries, albedoHandle, albedoPatches);
            addBatchEntry(entries, roughnessHandle, roughnessPatches);
            addBatchEntry(entries, metallicHandle, metallicPatches);
            addBatchEntry(entries, emissiveHandle, emissivePatches);
            addBatchEntry(entries, sssHandle, sssPatches);

            TexturePatchInfo info = new TexturePatchInfo();
            info.entries = entries.toArray(new TextureBatchEntry[0]);
            api.updateTextureFromMemory(info);

        } catch (Exception e) {
            LOGGER.error("Error flushing animation patches", e);
        } finally {
            for (ByteBuffer buffer : ownedBuffers) {
                DirectBufferPool.release(buffer);
            }
            pendingPatches.clear();
        }
    }

    private static void ensureScratch(int byteCount) {
        if (scratch.length < byteCount) {
            scratch = new byte[byteCount];
        }
    }

    private static TexturePatch createPatch(PatchRecord p, ByteBuffer data, int rowPitch, int format) {
        TexturePatch patch = new TexturePatch();
        patch.dstX = p.dstX;
        patch.dstY = p.dstY;
        patch.width = p.width;
        patch.height = p.height;
        patch.pixelData = data;
        patch.rowPitch = rowPitch;
        patch.format = format;
        return patch;
    }

    private static void addBatchEntry(List<TextureBatchEntry> entries, long handle, TexturePatch[] patches) {
        if (handle == 0 || patches.length == 0) {
            return;
        }
        TextureBatchEntry entry = new TextureBatchEntry();
        entry.handle = handle;
        entry.patches = patches;
        entries.add(entry);
    }

    private static void addBatchEntry(List<TextureBatchEntry> entries, long handle, List<TexturePatch> patches) {
        if (handle == 0 || patches.isEmpty()) {
            return;
        }
        addBatchEntry(entries, handle, patches.toArray(new TexturePatch[0]));
    }

    public static void clear() {
        // 清空待处理列表前先关闭入队，防止新增记录与清理发生竞争。
        active = false;
        pendingPatches.clear();
        labPBRMap = null;
        blockAtlasSpriteNames = null;
        blockAtlasId = null;
        memoryAccess = null;
        animationPlayback.clear();
        expectedThread = null;
        currentAtlasId.remove();
        LOGGER.info("AtlasAnimationForwarder cleared");
    }

    public static void beginAtlasUpload(Object atlasId) {
        currentAtlasId.set(atlasId);
    }

    public static void endAtlasUpload() {
        currentAtlasId.remove();
    }

    /** 暂停排队并丢弃尚未提交的记录，保留图集和已缓存的 LabPBR 数据以便恢复。 */
    public static void pause() {
        active = false;
        pendingPatches.clear();
        animationPlayback.clear();
    }

    public static void resume() {
        active = blockAtlasSpriteNames != null;
    }

    public interface MemoryAccess {
        ByteBuffer view(long address, int length);
    }

    private AtlasAnimationForwarder() {}
}
