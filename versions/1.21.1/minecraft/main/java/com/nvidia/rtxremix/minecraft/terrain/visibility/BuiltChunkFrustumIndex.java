/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import java.util.LinkedHashSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.AABB;

/** 已发布的区段粗粒度视锥索引，按原版遍历顺序保存可见候选集。 */
public final class BuiltChunkFrustumIndex {
    private static final int FRESH = 0;
    private static final int IN_USE = 1;
    private static final int RETIRED = 2;

    private static final HierarchicalFrustumCuller.EntryBounds<SectionRenderDispatcher.RenderSection> CHUNK_BOUNDS =
            (chunk, out) -> {
                AABB bounds = chunk.getBoundingBox();
                out[0] = bounds.minX;
                out[1] = bounds.minY;
                out[2] = bounds.minZ;
                out[3] = bounds.maxX;
                out[4] = bounds.maxY;
                out[5] = bounds.maxZ;
            };

    private final Object state;
    private final LinkedHashSet<?> chunks;
    private final HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> culler;
    private final IntConsumer rebucketMovedSlot;
    private final AtomicInteger use = new AtomicInteger(FRESH);
    private long reconciledSequence;

    BuiltChunkFrustumIndex(
            Object state,
            LinkedHashSet<?> chunks,
            HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> culler,
            long reconciledSequence) {
        this.state = state;
        this.chunks = chunks;
        this.culler = culler;
        this.reconciledSequence = reconciledSequence;
        this.rebucketMovedSlot = slot -> culler.rebucket(slot, CHUNK_BOUNDS);
    }

    public Object state() {
        return state;
    }

    public LinkedHashSet<?> chunks() {
        return chunks;
    }

    /** 渲染线程申请使用索引，索引退役后拒绝新申请。 */
    public boolean tryAcquire() {
        return use.compareAndSet(FRESH, IN_USE);
    }

    /** 释放本次成功申请的读取权。 */
    public void release() {
        use.set(FRESH);
    }

    /** 没有使用者时收回可复用的剔除器，仍有人使用则返回空值。 */
    public HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> tryRetire() {
        return use.compareAndSet(FRESH, RETIRED) ? culler : null;
    }

    /** 已索引的区段数，可用于估算校正或查询的遍历规模。 */
    public int size() {
        return culler.size();
    }

    /** 补录索引发布后可见性图新抵达的区段。 */
    public void add(SectionRenderDispatcher.RenderSection chunk) {
        add(culler, chunk);
    }

    static void add(HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> culler, SectionRenderDispatcher.RenderSection chunk) {
        AABB bounds = chunk.getBoundingBox();
        culler.add(chunk, chunk.index,
                bounds.minX, bounds.minY, bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ);
    }

    /** 根据槽位移动记录，重新分组上次同步之后位置发生变化的区段。 */
    public void reconcile(ChunkSlotMoveLog moveLog) {
        long moveSequence = moveLog.sequence();
        if (reconciledSequence == moveSequence) {
            return;
        }
        if (!moveLog.replay(reconciledSequence, moveSequence, rebucketMovedSlot)) {
            culler.rebucketAll(CHUNK_BOUNDS);
        }
        reconciledSequence = moveSequence;
    }

    /** 按遍历图顺序输出视锥内可见的区段。 */
    public void forEachVisible(HierarchicalFrustumCuller.BoxClassifier cellClassifier,
                               Predicate<? super SectionRenderDispatcher.RenderSection> chunkTest,
                               Consumer<? super SectionRenderDispatcher.RenderSection> consumer) {
        culler.forEachVisible(cellClassifier, chunkTest, consumer);
    }
}
