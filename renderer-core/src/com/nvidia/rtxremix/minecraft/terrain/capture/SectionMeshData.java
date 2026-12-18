/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.core.terrain.TerrainCategory;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单个区块区段内已分类的交错网格数据。每个 {@link Surface} 对应一个 (category, bucketKey) 组合，
 * 其顶点已采用 HardcodedVertex 布局，步幅为 64 字节。
 *
 * <p>位置使用区段局部坐标。列网格构建器加上各区段在列中的偏移，再由 Remix 实例变换将整列网格放置在相对渲染原点的位置。
 *
 * <p>顶点缓冲区使用 {@link DirectBufferPool} 的堆外内存。已加载的世界为每个区段保留一份数据以便重新合并区块列，
 * 若使用堆数组，这些数据会成为每次大型垃圾回收都要标记并移动的大量存活对象。堆外内存没有垃圾回收器，必须显式管理所有权。
 * 每个实例最初持有一个引用，由工作线程、捕获队列、地形条目依次接管。若列构建任务在另一线程读取缓冲区，须调用 {@link #retain()}
 * 取得独立引用并在完成时释放。区段被替换、移除或拒收时，所有者释放自身引用。最后一次 {@link #release()} 把缓冲区归还给池，
 * 之后 {@link #surfaces()} 会拒绝继续提供缓冲区。缓存的哈希值和字节估算仍可读取，以便比较被替换的条目。
 */
public final class SectionMeshData {

    /**
     * 区段内的单个网格表面分组。
     * @param category 区块管理器类别，例如 CAT_SOLID 或 CAT_CUTOUT
     * @param bucketKey 材质分组键，例如 solid、cutout_mipped、water 或 solid_sss
     * @param vertexBuffer 按 HardcodedVertex 交错排列的顶点，每顶点 64 字节。生产环境使用池化直接缓冲区，
     *         起始位置为 0，读取上限为有效数据的长度
     * @param vertexCount 顶点数量
     * @param indexCount 索引数量
     * @param canonicalQuadIndices 索引遵循 DirectQuadWriter 固定的逐四边形模式时为真。当前管线只产生这种索引，分页也要求此模式
     */
    public static final class Surface {
        private final int category;
        private final String bucketKey;
        private final ByteBuffer vertexBuffer;
        private final int vertexCount;
        private final int indexCount;
        private final boolean canonicalQuadIndices;

        public Surface(int category, String bucketKey, ByteBuffer vertexBuffer,
                       int vertexCount, int indexCount, boolean canonicalQuadIndices) {
            this.category = category;
            this.bucketKey = bucketKey;
            this.vertexBuffer = vertexBuffer;
            this.vertexCount = vertexCount;
            this.indexCount = indexCount;
            this.canonicalQuadIndices = canonicalQuadIndices;
        }

        public int category() { return category; }
        public String bucketKey() { return bucketKey; }
        public ByteBuffer vertexBuffer() { return vertexBuffer; }
        public int vertexCount() { return vertexCount; }
        public int indexCount() { return indexCount; }
        public boolean canonicalQuadIndices() { return canonicalQuadIndices; }
    }

    private final List<Surface> surfaces;
    private final int cachedHash;
    private final int[] categoryHashes;
    private final long[] categoryEstimatedMeshBytes;
    private final AtomicInteger references = new AtomicInteger(1);

    public SectionMeshData(List<Surface> surfaces) {
        this(surfaces, computeHash(surfaces));
    }

    SectionMeshData(List<Surface> surfaces, int contentHash) {
        this.surfaces = Collections.unmodifiableList(new ArrayList<>(surfaces));
        this.cachedHash = contentHash;
        this.categoryHashes = computeCategoryHashes(this.surfaces);
        this.categoryEstimatedMeshBytes = estimateCategoryMeshBytes(this.surfaces);
    }

    /**
     * 返回可供读取或合并的表面。
     * @throws IllegalStateException 最后一个引用已释放时抛出，此时缓冲区可能已分给另一区段
     */
    public List<Surface> surfaces() {
        if (references.get() <= 0) {
            throw new IllegalStateException("section mesh data read after release");
        }
        return surfaces;
    }

    /**
     * 区段是否生成过表面。此信息只依赖列表结构，释放后仍与缓存哈希和字节估算一样有效。列表本身保留，仅回收它引用的缓冲区。
     */
    public boolean isEmpty() { return surfaces.isEmpty(); }

    /** 为其他线程上的读取者增加一个引用，须与 {@link #release()} 配对。 */
    public void retain() {
        int previous = references.getAndUpdate(count -> count > 0 ? count + 1 : count);
        if (previous <= 0) {
            throw new IllegalStateException("section mesh data retained after release");
        }
    }

    /**
     * 释放一个引用。最后一次释放将全部缓冲区归还 {@link DirectBufferPool}。超额释放属于重复释放，应立即报错，避免同一缓冲区两次入池。
     */
    public void release() {
        int remaining = references.decrementAndGet();
        if (remaining > 0) {
            return;
        }
        if (remaining < 0) {
            references.incrementAndGet();
            throw new IllegalStateException("section mesh data released more often than retained");
        }
        for (Surface surface : surfaces) {
            DirectBufferPool.release(surface.vertexBuffer);
        }
    }

    /** 返回某一类别的原生顶点和索引数据估算字节数。 */
    public long categoryEstimatedMeshBytes(int category) {
        validateCategory(category);
        return categoryEstimatedMeshBytes[category];
    }

    /**
     * 返回预先计算的内容哈希。计算在工作线程构造对象时完成，不占用渲染线程。
     */
    public int contentHash() { return cachedHash; }

    /**
     * 返回指定渲染类别的预计算内容哈希。空类别的哈希固定为零。
     */
    public int categoryContentHash(int category) {
        validateCategory(category);
        return categoryHashes[category];
    }

    private static int computeHash(List<Surface> surfaces) {
        int h = surfaces.size();
        for (Surface s : surfaces) {
            h = h * 31 + surfaceHash(s);
        }
        return h;
    }

    private static int[] computeCategoryHashes(List<Surface> surfaces) {
        int[] hashes = new int[TerrainCategory.COUNT];
        boolean[] present = new boolean[TerrainCategory.COUNT];
        for (Surface surface : surfaces) {
            int category = surface.category;
            if (!isValidCategory(category)) continue;
            if (!present[category]) {
                hashes[category] = 1;
                present[category] = true;
            }
            hashes[category] = hashes[category] * 31 + surfaceHash(surface);
        }
        for (int category = 0; category < hashes.length; category++) {
            if (present[category] && hashes[category] == 0) hashes[category] = 1;
        }
        return hashes;
    }

    private static int surfaceHash(Surface surface) {
        int hash = surface.category;
        hash = hash * 31 + surface.bucketKey.hashCode();
        hash = hash * 31 + surface.vertexCount;
        hash = hash * 31 + surface.indexCount;
        hash = hash * 31 + (surface.canonicalQuadIndices ? 1 : 0);

        ByteBuffer vertices = surface.vertexBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        vertices.position(0).limit(surface.vertexCount * 64);
        while (vertices.remaining() >= Integer.BYTES) hash = hash * 31 + vertices.getInt();

        return hash;
    }

    private static long[] estimateCategoryMeshBytes(List<Surface> surfaces) {
        long[] bytes = new long[TerrainCategory.COUNT];
        for (Surface s : surfaces) {
            if (!isValidCategory(s.category)) continue;
            bytes[s.category] += (long) s.vertexCount * 64L;
            bytes[s.category] += (long) s.indexCount * Integer.BYTES;
        }
        return bytes;
    }

    private static boolean isValidCategory(int category) {
        return category >= 0 && category < TerrainCategory.COUNT;
    }

    private static void validateCategory(int category) {
        if (!isValidCategory(category)) {
            throw new IllegalArgumentException("Invalid terrain mesh category " + category);
        }
    }
}
