/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import java.util.LinkedHashSet;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/** 跟随原版完整可见性遍历构建后台视锥索引。 */
public final class BuiltChunkFrustumIndexBuild {
    private final long moveSequence;
    private final HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> culler;
    private LinkedHashSet<?> chunks;

    /** 允许传入已退役索引归还的剔除器以复用存储。 */
    public BuiltChunkFrustumIndexBuild(long moveSequence, HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> recycled) {
        this.moveSequence = moveSequence;
        if (recycled != null) {
            recycled.clear();
            this.culler = recycled;
        } else {
            this.culler = new HierarchicalFrustumCuller<>();
        }
    }

    /** 按原版图遍历抵达的顺序登记区段。 */
    public void add(LinkedHashSet<?> chunks, SectionRenderDispatcher.RenderSection chunk) {
        if (this.chunks == null) {
            this.chunks = chunks;
        } else if (this.chunks != chunks) {
            throw new IllegalStateException("Full visibility build changed storage");
        }
        BuiltChunkFrustumIndex.add(culler, chunk);
    }

    /** 为指定状态生成索引，没有可索引的区段时返回空值。 */
    public BuiltChunkFrustumIndex publish(Object state) {
        if (chunks == null) {
            return null;
        }
        return new BuiltChunkFrustumIndex(state, chunks, culler, moveSequence);
    }
}
