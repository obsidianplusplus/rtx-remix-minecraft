/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import net.minecraft.client.renderer.SectionOcclusionGraph.Node;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.Direction;

/** 每个区段槽位复用一份可见性遍历信息。 */
public final class ChunkInfoPool {
    private final Node[] infos;
    private final int[] claimed;
    private int walk = 1;

    public ChunkInfoPool(int chunkCount) {
        infos = new Node[Math.max(1, chunkCount)];
        claimed = new int[Math.max(1, chunkCount)];
    }

    /** 开始新的遍历，允许重新领取所有槽位。 */
    public void beginWalk() {
        if (++walk == 0) {
            Arrays.fill(claimed, 0);
            walk = 1;
        }
    }

    /** 读取本轮遍历中的区段信息，首次领取时初始化。 */
    public Node acquire(SectionRenderDispatcher.RenderSection chunk, @Nullable Direction direction, int propagationLevel) {
        int index = chunk.index;
        if (index < 0 || index >= infos.length || claimed[index] == walk) {
            return new Node(chunk, direction, propagationLevel);
        }
        claimed[index] = walk;
        Node info = infos[index];
        if (info == null || info.section != chunk) {
            info = new Node(chunk, direction, propagationLevel);
            infos[index] = info;
            return info;
        }
        info.sourceDirections = 0;
        if (direction != null) {
            info.addSourceDirection(direction);
        }
        info.directions = 0;
        info.step = propagationLevel;
        return info;
    }
}
