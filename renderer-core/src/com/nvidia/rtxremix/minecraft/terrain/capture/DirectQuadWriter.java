/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.core.terrain.TerrainCategory;
import com.nvidia.rtxremix.core.terrain.TerrainMaterialSet;
import com.nvidia.rtxremix.core.terrain.TerrainProfile;
import com.nvidia.rtxremix.core.terrain.TerrainRenderLayer;
import com.nvidia.rtxremix.core.terrain.TerrainTexturePolicy;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 直接按分组把方块四边形写入交错排列的 {@link ByteBuffer}，采用 HardcodedVertex 布局，步幅为 64 字节。
 * 位置保留区段局部坐标，使列网格能通过实例变换定位，避免将很大的世界坐标烘焙到底层加速结构（BLAS）的顶点中。
 *
 * <p>每个方块分两步处理。
 * <ol>
 *   <li>{@link #stageQuad} 将顶点和元数据写入展平的暂存数组。</li>
 *   <li>{@link #flushBlock} 检测覆盖层，再写入最终分组缓冲区。</li>
 * </ol>
 *
 * <p>所有方块处理完毕后，由 {@link #buildMeshData} 生成紧凑的 {@link SectionMeshData}。
 *
 * <p>每个工作线程各有一个实例，由 {@link BlockQuadEmitter} 中的 ThreadLocal 管理。
 */
public final class DirectQuadWriter {

    private static final int STRIDE = HardcodedVertex.STRIDE; // 64
    private static final int INDICES_PER_QUAD = 6;
    private static final int MAX_BLOCK_QUADS = 128;
    private static final float DECAL_NORMAL_DOT_EPSILON = 0.999f;
    private static final float DECAL_PLANE_DISTANCE_EPSILON = 1.0E-3f;
    private static final float DECAL_OVERLAP_EPSILON = 1.0E-4f;

    /**
     * 16×16×16 区段按 4096 个方块各 6 面估算，最多 24576 个四边形。此值只是分组缓冲区的增长上限，不用于初始分配。
     */
    private static final int MAX_SECTION_QUADS = 24576;
    private static final int MAX_VERT_BUF_SIZE = MAX_SECTION_QUADS * 4 * STRIDE;
    /** 初始容量为 128 个四边形，以减少小型区段分组的内存开销。 */
    private static final int INITIAL_QUADS    = 128;
    private static final int INITIAL_VERT_SIZE = INITIAL_QUADS * 4 * STRIDE;       // 32 KB

    /** 所有线程的 DirectQuadWriter 分组缓冲区合计分配的字节数。 */
    private static final AtomicLong totalAllocatedBytes = new AtomicLong();
    private static final AtomicLong totalGrowthEvents = new AtomicLong();
    private static final AtomicLong totalGrowthCopiedBytes = new AtomicLong();

    /** 返回全部工作线程的分组缓冲区占用总字节数。 */
    public static long getTotalAllocatedBytes() { return totalAllocatedBytes.get(); }
    public static long drainGrowthEvents() { return totalGrowthEvents.getAndSet(0); }
    public static long drainGrowthCopiedBytes() { return totalGrowthCopiedBytes.getAndSet(0); }

    // ── 按组输出 ──

    @SuppressWarnings("unchecked")
    private final Map<String, BucketBuffer>[] bucketsByCategory = new Map[TerrainCategory.COUNT];
    private final List<BucketBuffer> bucketOrder = new ArrayList<>();
    private int lastBucketCategory = -1;
    private String lastBucketKey;
    private BucketBuffer lastBucket;

    public DirectQuadWriter() {
        for (int i = 0; i < bucketsByCategory.length; i++) {
            bucketsByCategory[i] = new LinkedHashMap<>();
        }
    }

    static final class BucketBuffer {
        final int category;
        final String key;
        ByteBuffer vertices;
        int vertexCount;
        int indexCount;
        int vertexHash;

        BucketBuffer(int category, String key) {
            this.category = category;
            this.key = key;
            vertices = ByteBuffer.allocate(INITIAL_VERT_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            totalAllocatedBytes.addAndGet(INITIAL_VERT_SIZE);
        }

        int allocatedBytes() { return vertices.capacity(); }

        void writeQuad(float[] pos, int posOff,
                        float[] uvs, int uvOff,
                        float nx, float ny, float nz,
                        int color, int boundsMin, int boundsMax) {
            ensureVertexCapacity((vertexCount + 4) * STRIDE);

            for (int v = 0; v < 4; v++) {
                int wo = (vertexCount + v) * STRIDE;
                float x = pos[posOff + v * 3];
                float y = pos[posOff + v * 3 + 1];
                float z = pos[posOff + v * 3 + 2];
                vertices.putFloat(wo,      x);
                vertices.putFloat(wo + 4,  y);
                vertices.putFloat(wo + 8,  z);
                vertices.putFloat(wo + 12, nx);
                vertices.putFloat(wo + 16, ny);
                vertices.putFloat(wo + 20, nz);
                vertices.putFloat(wo + 24, uvs[uvOff + v * 2]);
                vertices.putFloat(wo + 28, uvs[uvOff + v * 2 + 1]);
                vertices.putInt(wo + 32,   color);
                vertices.putInt(wo + 36,   boundsMin);
                vertices.putInt(wo + 40,   boundsMax);
                hashVertex(x, y, z,
                           nx, ny, nz,
                           uvs[uvOff + v * 2],
                           uvs[uvOff + v * 2 + 1],
                           color, boundsMin, boundsMax);
            }
            vertexCount += 4;
            indexCount += INDICES_PER_QUAD;
        }

        private void ensureVertexCapacity(int requiredBytes) {
            if (requiredBytes <= vertices.capacity()) return;
            int oldCap = vertices.capacity();
            int newCap = oldCap;
            while (newCap < requiredBytes) newCap *= 2;
            if (newCap > MAX_VERT_BUF_SIZE) newCap = MAX_VERT_BUF_SIZE;
            ByteBuffer grown = ByteBuffer.allocate(newCap).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer src = vertices.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            src.position(0).limit(vertexCount * STRIDE);
            grown.put(src);
            vertices = grown;
            totalAllocatedBytes.addAndGet(newCap - oldCap);
            totalGrowthEvents.incrementAndGet();
            totalGrowthCopiedBytes.addAndGet((long) vertexCount * STRIDE);
        }

        void reset() {
            vertexCount = 0;
            indexCount = 0;
            vertexHash = 0;
        }

        int appendToContentHash(int h) {
            int surfaceHash = category;
            surfaceHash = surfaceHash * 31 + key.hashCode();
            surfaceHash = surfaceHash * 31 + vertexCount;
            surfaceHash = surfaceHash * 31 + indexCount;
            surfaceHash = surfaceHash * 31 + 1; // 统一的四边形索引。
            surfaceHash = appendHash(
                    surfaceHash, vertexHash, vertexCount * (STRIDE / Integer.BYTES));
            return h * 31 + surfaceHash;
        }

        private void hashVertex(float px, float py, float pz,
                                float nx, float ny, float nz,
                                float u, float v,
                                int color, int boundsMin, int boundsMax) {
            int h = vertexHash;
            h = mixFloat(h, px);
            h = mixFloat(h, py);
            h = mixFloat(h, pz);
            h = mixFloat(h, nx);
            h = mixFloat(h, ny);
            h = mixFloat(h, nz);
            h = mixFloat(h, u);
            h = mixFloat(h, v);
            h = h * 31 + color;
            h = h * 31 + boundsMin;
            h = h * 31 + boundsMax;

            // SectionMeshData 对顶点的全部 64 字节计算哈希，
            // 包括 HardcodedVertex 中清零的填充整数字段。
            for (int i = 0; i < 5; i++) h *= 31;
            vertexHash = h;
        }
    }

    // ── 逐方块暂存，使用展平数组，不临时分配 ──

    private int stageCount;
    private final float[] stagePos = new float[MAX_BLOCK_QUADS * 12];
    private final float[] stageUvs = new float[MAX_BLOCK_QUADS * 8];
    private final float[] stageNx  = new float[MAX_BLOCK_QUADS];
    private final float[] stageNy  = new float[MAX_BLOCK_QUADS];
    private final float[] stageNz  = new float[MAX_BLOCK_QUADS];
    private final int[]   stageColor = new int[MAX_BLOCK_QUADS];
    private final Object[] stageSpriteId = new Object[MAX_BLOCK_QUADS];
    private final float[] stageSU0 = new float[MAX_BLOCK_QUADS];
    private final float[] stageSV0 = new float[MAX_BLOCK_QUADS];
    private final float[] stageSU1 = new float[MAX_BLOCK_QUADS];
    private final float[] stageSV1 = new float[MAX_BLOCK_QUADS];
    private final String[] stageLayer = new String[MAX_BLOCK_QUADS];
    private final boolean[] stageOverlay = new boolean[MAX_BLOCK_QUADS];
    private final boolean[] stageNeedsAlphaBlend = new boolean[MAX_BLOCK_QUADS];
    private final TerrainTexturePolicy.SpriteFacts[] stageSpriteEntry =
            new TerrainTexturePolicy.SpriteFacts[MAX_BLOCK_QUADS];
    private final int[] stageCategory = new int[MAX_BLOCK_QUADS];
    private final boolean[] stageDiscarded = new boolean[MAX_BLOCK_QUADS];

    // ── 公共接口 ──

    /** 重置全部分组缓冲区，为新区段做准备。 */
    public void beginSection() {
        beginSection(0, 0, 0);
    }

    /** 重置全部分组缓冲区，为新区段做准备。 */
    public void beginSection(int sectionMinY) {
        beginSection(0, sectionMinY, 0);
    }

    /** 重置全部分组缓冲区，为新区段做准备。 */
    public void beginSection(int sectionMinX, int sectionMinY, int sectionMinZ) {
        for (BucketBuffer bb : bucketOrder) bb.reset();
        lastBucketCategory = -1;
        lastBucketKey = null;
        lastBucket = null;
        stageCount = 0;
    }

    /** 释放所有分组缓冲区，以便垃圾回收器回收内存。 */
    public void releaseBuffers() {
        for (BucketBuffer bb : bucketOrder) {
            totalAllocatedBytes.addAndGet(-(long) bb.allocatedBytes());
        }
        for (Map<String, BucketBuffer> buckets : bucketsByCategory) {
            buckets.clear();
        }
        bucketOrder.clear();
        lastBucketCategory = -1;
        lastBucketKey = null;
        lastBucket = null;
    }

    /**
     * 为当前方块暂存一个四边形。位置须已包含方块在区段内的偏移，此时尚不写入输出缓冲区。
     */
    public void stageQuad(float[] positions, float[] uvs,
                           float nx, float ny, float nz,
                           int color, Object spriteId,
                           float su0, float sv0, float su1, float sv1,
                           String renderLayer) {
        if (stageCount >= MAX_BLOCK_QUADS) return;
        int i = stageCount++;
        System.arraycopy(positions, 0, stagePos, i * 12, 12);
        System.arraycopy(uvs, 0, stageUvs, i * 8, 8);
        stageNx[i] = nx; stageNy[i] = ny; stageNz[i] = nz;
        stageColor[i] = color;
        stageSpriteId[i] = spriteId;
        stageSU0[i] = su0; stageSV0[i] = sv0;
        stageSU1[i] = su1; stageSV1[i] = sv1;
        stageLayer[i] = renderLayer;
        stageOverlay[i] = false;
        stageDiscarded[i] = false;
    }

    /** 容器的外壳可以是不透明层，内部水面仍需独立的半透明材质。 */
    public void writeStillWaterQuad(float[] positions, float[] uvs,
                                    float nx, float ny, float nz, int color) {
        getBucket(TerrainCategory.TRANSLUCENT, TerrainMaterialSet.STILL_WATER_BUCKET)
                .writeQuad(positions, 0, uvs, 0, nx, ny, nz, color,
                        HardcodedVertex.packHalf2x16(0, 0), HardcodedVertex.packHalf2x16(1, 1));
    }

    /** 直接写入流体表面，无需判断重叠贴花。 */
    public void writeFluidQuad(float[] positions, float[] uvs,
                                float nx, float ny, float nz,
                                int color, Object spriteId,
                                float su0, float sv0, float su1, float sv1,
                                String renderLayer, TerrainTexturePolicy tex) {

        int layerType = TerrainRenderLayer.type(renderLayer);
        boolean isWater = spriteId == null;

        int cat = isBlendedLayer(renderLayer) ? TerrainCategory.TRANSLUCENT
                                              : TerrainCategory.SOLID;

        String bk = isWater ? "water" : renderLayer;
        TerrainTexturePolicy.SpriteFacts se = (spriteId != null && tex != null)
                ? tex.sprite(spriteId) : null;
        if (se != null && se.hasSss() && tex != null && tex.hasSssMaterial(layerType)) {
            bk = sssBucketKeyForOriginalLayer(renderLayer, bk);
        }
        final String bucketKey = bk;

        BucketBuffer bb = getBucket(cat, bucketKey);

        int boundsMin = isWater ? HardcodedVertex.packHalf2x16(0, 0)
                                : HardcodedVertex.packHalf2x16(su0, sv0);
        int boundsMax = isWater ? HardcodedVertex.packHalf2x16(1, 1)
                                : HardcodedVertex.packHalf2x16(su1, sv1);

        bb.writeQuad(positions, 0, uvs, 0, nx, ny, nz, color, boundsMin, boundsMax);
    }

    /**
     * 检测暂存四边形的覆盖关系，再全部写入对应的分组缓冲区。每个方块完成所有 {@link #stageQuad} 调用后执行一次。
     */
    public void flushBlock(TerrainTexturePolicy tex) {
        if (stageCount == 0) return;
        detectOverlays(tex);

        int solidType = TerrainRenderLayer.type("solid");
        classifyStagedQuads(solidType);
        discardDuplicateCutoutBackfaces();

        for (int i = 0; i < stageCount; i++) {
            if (stageDiscarded[i]) continue;

            String layer = stageLayer[i];
            int layerType = TerrainRenderLayer.type(layer);

            TerrainTexturePolicy.SpriteFacts se = stageSpriteEntry[i];
            int cat = stageCategory[i];

            String bk = layer;
            if (cat == TerrainCategory.SOLID && layerType != solidType) {
                bk = "solid";
            }
            if (se != null && se.hasSss() && tex != null && tex.hasSssMaterial(layerType)) {
                bk = sssBucketKeyForOriginalLayer(layer, bk);
            }
            final String bucketKey = bk;

            BucketBuffer bb = getBucket(cat, bucketKey);

            int boundsMin = HardcodedVertex.packHalf2x16(stageSU0[i], stageSV0[i]);
            int boundsMax = HardcodedVertex.packHalf2x16(stageSU1[i], stageSV1[i]);

            bb.writeQuad(stagePos, i * 12, stageUvs, i * 8,
                         stageNx[i], stageNy[i], stageNz[i],
                         stageColor[i], boundsMin, boundsMax);
        }

        Arrays.fill(stageSpriteId, 0, stageCount, null);
        Arrays.fill(stageLayer, 0, stageCount, null);
        Arrays.fill(stageSpriteEntry, 0, stageCount, null);
        Arrays.fill(stageDiscarded, 0, stageCount, false);
        stageCount = 0;
    }

    private void classifyStagedQuads(int solidType) {
        for (int i = 0; i < stageCount; i++) {
            String layer = stageLayer[i];
            int layerType = TerrainRenderLayer.type(layer);
            TerrainTexturePolicy.SpriteFacts sprite = stageSpriteEntry[i];

            if (stageOverlay[i]) {
                stageCategory[i] = TerrainCategory.OVERLAY;
            } else if (isBlendedLayer(layer)) {
                stageCategory[i] = TerrainCategory.TRANSLUCENT;
            } else if (layerType == solidType || (sprite != null && !sprite.hasTransparency())) {
                stageCategory[i] = TerrainCategory.SOLID;
            } else {
                stageCategory[i] = TerrainCategory.CUTOUT;
            }
        }
    }

    private void discardDuplicateCutoutBackfaces() {
        for (int i = 0; i < stageCount; i++) {
            if (stageDiscarded[i] || stageCategory[i] != TerrainCategory.CUTOUT) continue;

            for (int j = i + 1; j < stageCount; j++) {
                if (!stageDiscarded[j]
                        && stageCategory[j] == TerrainCategory.CUTOUT
                        && isDuplicateCutoutBackface(i, j)) {
                    stageDiscarded[j] = true;
                }
            }
        }
    }

    private boolean isDuplicateCutoutBackface(int a, int b) {
        float normalDot = stageNx[a] * stageNx[b]
                + stageNy[a] * stageNy[b]
                + stageNz[a] * stageNz[b];
        if (normalDot > -DECAL_NORMAL_DOT_EPSILON) return false;

        if (stageColor[a] != stageColor[b]
                || !Objects.equals(stageSpriteId[a], stageSpriteId[b])
                || !Objects.equals(stageLayer[a], stageLayer[b])
                || stageSU0[a] != stageSU0[b]
                || stageSV0[a] != stageSV0[b]
                || stageSU1[a] != stageSU1[b]
                || stageSV1[a] != stageSV1[b]) {
            return false;
        }

        return haveSameUnorderedPositions(a * 12, b * 12);
    }

    private boolean haveSameUnorderedPositions(int aPos, int bPos) {
        int matchedVertices = 0;
        for (int aVertex = 0; aVertex < 4; aVertex++) {
            int ai = aPos + aVertex * 3;
            boolean matched = false;
            for (int bVertex = 0; bVertex < 4; bVertex++) {
                int bit = 1 << bVertex;
                if ((matchedVertices & bit) != 0) continue;

                int bi = bPos + bVertex * 3;
                if (stagePos[ai] == stagePos[bi]
                        && stagePos[ai + 1] == stagePos[bi + 1]
                        && stagePos[ai + 2] == stagePos[bi + 2]) {
                    matchedVertices |= bit;
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    /**
     * 将积累的分组数据整理为紧凑的 {@link SectionMeshData}。每个表面精确复制到 {@link DirectBufferPool} 提供的等长缓冲区，
     * 由返回的数据对象持有。容量较大的工作缓冲区仍由写入器保留并复用。
     */
    public SectionMeshData buildMeshData() {
        int activeBuckets = 0;
        int totalVerts = 0;
        for (BucketBuffer bb : bucketOrder) {
            if (bb.vertexCount > 0) {
                activeBuckets++;
                totalVerts += bb.vertexCount;
            }
        }
        try (TerrainProfile.Scope buildScope = TerrainProfile.begin("buildMeshData")) {
            buildScope.surfaceCount(activeBuckets)
                    .vertexCount(totalVerts)
                    .bytes((long) totalVerts * STRIDE);
            List<SectionMeshData.Surface> surfaces = new ArrayList<>();
            int contentHash = activeBuckets;

            // SectionMeshData 创建后才接管这些缓冲区。在此之前它们仍归当前写入器所有，
            // 若申请失败或构造函数拒绝表面数据而抛出异常，
            // 必须归还已经复制完的缓冲区。
            boolean transferred = false;
            try {
                for (BucketBuffer bb : bucketOrder) {
                    if (bb.vertexCount == 0) continue;
                    contentHash = bb.appendToContentHash(contentHash);

                    int vBytes = bb.vertexCount * STRIDE;
                    ByteBuffer vb = DirectBufferPool.acquire(vBytes);
                    ByteBuffer srcV = bb.vertices.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    srcV.position(0).limit(vBytes);
                    vb.put(srcV);
                    vb.flip();

                    surfaces.add(new SectionMeshData.Surface(
                            bb.category, bb.key, vb, bb.vertexCount, bb.indexCount, true));
                }

                SectionMeshData data = new SectionMeshData(surfaces, contentHash);
                transferred = true;
                return data;
            } finally {
                if (!transferred) {
                    for (SectionMeshData.Surface surface : surfaces) {
                        DirectBufferPool.release(surface.vertexBuffer());
                    }
                }
            }
        }
    }

    private static int mixFloat(int h, float value) {
        return h * 31 + Float.floatToRawIntBits(value);
    }

    static int appendHash(int seed, int valueHash, int valueCount) {
        return seed * pow31(valueCount) + valueHash;
    }

    private static int pow31(int exponent) {
        int result = 1;
        int base = 31;
        int remaining = exponent;
        while (remaining != 0) {
            if ((remaining & 1) != 0) result *= base;
            base *= base;
            remaining >>>= 1;
        }
        return result;
    }

    // ── 覆盖层检测 ──

    private void detectOverlays(TerrainTexturePolicy tex) {
        boolean hasCandidate = false;
        boolean hasBase = false;
        for (int i = 0; i < stageCount; i++) {
            Object spriteId = stageSpriteId[i];
            TerrainTexturePolicy.SpriteFacts sprite = spriteId != null && tex != null
                    ? tex.sprite(spriteId)
                    : null;
            stageSpriteEntry[i] = sprite;
            boolean needsBlend = isBlendedLayer(stageLayer[i])
                    || (sprite != null && quadSamplesTransparentTexels(i, sprite));
            stageNeedsAlphaBlend[i] = needsBlend;
            hasCandidate |= needsBlend;
            hasBase |= !needsBlend;
        }
        if (!hasCandidate || !hasBase) return;

        for (int i = 0; i < stageCount; i++) {
            if (!stageNeedsAlphaBlend[i]) continue;

            for (int j = 0; j < stageCount; j++) {
                if (i == j || stageNeedsAlphaBlend[j]) continue;
                if (isCoplanarOverlappingDecal(i, j)) {
                    stageOverlay[i] = true;
                    break;
                }
            }
        }
    }

    private boolean quadSamplesTransparentTexels(
            int quadIdx, TerrainTexturePolicy.SpriteFacts se) {
        int uvOff = quadIdx * 8;
        float minU = Float.POSITIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < 4; v++) {
            float u = stageUvs[uvOff + v * 2];
            float vv = stageUvs[uvOff + v * 2 + 1];
            minU = Math.min(minU, u);
            minV = Math.min(minV, vv);
            maxU = Math.max(maxU, u);
            maxV = Math.max(maxV, vv);
        }
        return se.hasTransparency(minU, minV, maxU, maxV);
    }

    private boolean isCoplanarOverlappingDecal(int overlayIdx, int baseIdx) {
        float onx = stageNx[overlayIdx], ony = stageNy[overlayIdx], onz = stageNz[overlayIdx];
        float bnx = stageNx[baseIdx], bny = stageNy[baseIdx], bnz = stageNz[baseIdx];
        float dot = onx * bnx + ony * bny + onz * bnz;
        if (dot < DECAL_NORMAL_DOT_EPSILON) {
            return false;
        }

        int overlayPos = overlayIdx * 12;
        int basePos = baseIdx * 12;
        float overlayPlane = planeDistance(onx, ony, onz, overlayPos);
        float basePlane = planeDistance(bnx, bny, bnz, basePos);
        if (Math.abs(overlayPlane - basePlane) > DECAL_PLANE_DISTANCE_EPSILON) {
            return false;
        }

        int axis = dominantAxis(onx, ony, onz);
        return projectedBoundsOverlap(overlayPos, basePos, axis);
    }

    private float planeDistance(float nx, float ny, float nz, int posOff) {
        return nx * stagePos[posOff] + ny * stagePos[posOff + 1] + nz * stagePos[posOff + 2];
    }

    private static int dominantAxis(float nx, float ny, float nz) {
        float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (ax >= ay && ax >= az) return 0;
        return ay >= az ? 1 : 2;
    }

    private boolean projectedBoundsOverlap(int aPos, int bPos, int droppedAxis) {
        float aMin0 = Float.POSITIVE_INFINITY, aMax0 = Float.NEGATIVE_INFINITY;
        float aMin1 = Float.POSITIVE_INFINITY, aMax1 = Float.NEGATIVE_INFINITY;
        float bMin0 = Float.POSITIVE_INFINITY, bMax0 = Float.NEGATIVE_INFINITY;
        float bMin1 = Float.POSITIVE_INFINITY, bMax1 = Float.NEGATIVE_INFINITY;

        for (int v = 0; v < 4; v++) {
            int ai = aPos + v * 3;
            int bi = bPos + v * 3;
            float a0 = projectedCoord(stagePos[ai], stagePos[ai + 1], stagePos[ai + 2], droppedAxis, 0);
            float a1 = projectedCoord(stagePos[ai], stagePos[ai + 1], stagePos[ai + 2], droppedAxis, 1);
            float b0 = projectedCoord(stagePos[bi], stagePos[bi + 1], stagePos[bi + 2], droppedAxis, 0);
            float b1 = projectedCoord(stagePos[bi], stagePos[bi + 1], stagePos[bi + 2], droppedAxis, 1);

            aMin0 = Math.min(aMin0, a0); aMax0 = Math.max(aMax0, a0);
            aMin1 = Math.min(aMin1, a1); aMax1 = Math.max(aMax1, a1);
            bMin0 = Math.min(bMin0, b0); bMax0 = Math.max(bMax0, b0);
            bMin1 = Math.min(bMin1, b1); bMax1 = Math.max(bMax1, b1);
        }

        return rangesOverlap(aMin0, aMax0, bMin0, bMax0)
                && rangesOverlap(aMin1, aMax1, bMin1, bMax1);
    }

    private static float projectedCoord(float x, float y, float z, int droppedAxis, int component) {
        if (droppedAxis == 0) return component == 0 ? y : z;
        if (droppedAxis == 1) return component == 0 ? x : z;
        return component == 0 ? x : y;
    }

    private static boolean rangesOverlap(float aMin, float aMax, float bMin, float bMax) {
        return aMin < bMax - DECAL_OVERLAP_EPSILON
                && bMin < aMax - DECAL_OVERLAP_EPSILON;
    }

    private BucketBuffer getBucket(int category, String bucketKey) {
        if (category == lastBucketCategory
                && (bucketKey == lastBucketKey
                    || (bucketKey != null && bucketKey.equals(lastBucketKey)))) {
            return lastBucket;
        }

        Map<String, BucketBuffer> buckets = bucketsByCategory[category];
        BucketBuffer bb = buckets.get(bucketKey);
        if (bb == null) {
            bb = new BucketBuffer(category, bucketKey);
            buckets.put(bucketKey, bb);
            bucketOrder.add(bb);
        }
        lastBucketCategory = category;
        lastBucketKey = bucketKey;
        lastBucket = bb;
        return bb;
    }

    static String sssBucketKeyForOriginalLayer(String layer, String bucketKey) {
        if ("cutout".equals(layer)) return "cutout_sss";
        if ("cutout_mipped".equals(layer)) return "cutout_mipped_sss";
        return sssBucketKey(bucketKey);
    }

    private static String sssBucketKey(String bucketKey) {
        if ("solid".equals(bucketKey)) return "solid_sss";
        if ("cutout".equals(bucketKey)) return "cutout_sss";
        if ("cutout_mipped".equals(bucketKey)) return "cutout_mipped_sss";
        if ("translucent".equals(bucketKey)) return "translucent_sss";
        if ("glass".equals(bucketKey)) return "glass_sss";
        if ("water".equals(bucketKey)) return "water_sss";
        return bucketKey + "_sss";
    }

    /** 图层分类和材质选择使用同一套半透明规则，避免将冰重新归入实心材质。 */
    static boolean isBlendedLayer(String layer) {
        return TerrainRenderLayer.isBlended(layer);
    }

}
