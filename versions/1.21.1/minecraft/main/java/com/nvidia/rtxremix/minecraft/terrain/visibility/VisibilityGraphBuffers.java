/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.SectionOcclusionGraph.SectionToNodeMap;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/** 跨多次可见性遍历复用缓冲区，避免每帧重建中间集合。 */
public final class VisibilityGraphBuffers {
    /** 一份完整可见性状态所需的缓冲区。 */
    public static final class Buffers {
        public final ReachedChunkSet chunks;
        public final SectionToNodeMap infos;
        public final Long2ObjectOpenHashMap<List<SectionRenderDispatcher.RenderSection>> unbuiltNeighbours = new Long2ObjectOpenHashMap<>();
        public final ChunkInfoPool infoPool;

        Buffers(int chunkCount) {
            chunks = new ReachedChunkSet(chunkCount);
            infos = new SectionToNodeMap(Math.max(1, chunkCount));
            infoPool = new ChunkInfoPool(chunkCount);
        }

        void reset() {
            chunks.clear();
            Arrays.fill(infos.nodes, null);
            unbuiltNeighbours.clear();
            infoPool.beginWalk();
        }
    }

    private static Buffers[] sets = new Buffers[0];
    private static int chunkCount;
    private static int current;

    private VisibilityGraphBuffers() {
    }

    /** 按区段槽位总数调整容量。 */
    public static synchronized void configure(int newChunkCount) {
        chunkCount = newChunkCount;
        sets = new Buffers[] {new Buffers(newChunkCount), new Buffers(newChunkCount)};
        current = 0;
    }

    /** 切换并清空另一组缓冲区，避免覆盖仍在使用的状态。 */
    public static synchronized void rotate() {
        if (sets.length == 0) {
            configure(chunkCount);
        }
        current ^= 1;
        sets[current].reset();
    }

    /** 返回当前正在构建的状态应使用的缓冲区。 */
    public static synchronized Buffers current() {
        if (sets.length == 0) {
            configure(chunkCount);
        }
        return sets[current];
    }
}
