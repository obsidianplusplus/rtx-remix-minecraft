/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.terrain;

/**
 * 共享地形分类所需的纹理信息。加载器适配器可使用任意原生资源键类型，并通过 {@link Object} 提供。
 */
public interface TerrainTexturePolicy {
    SpriteFacts sprite(Object resourceKey);

    boolean hasSssMaterial(int layerType);

    interface SpriteFacts {
        boolean hasTransparency();

        boolean hasSss();

        boolean hasTransparency(float minU, float minV, float maxU, float maxV);
    }
}
