/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.terrain;

import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;

/** 核心统一按几何分组选择材质，各加载器只提供纹理和材质。 */
public interface TerrainMaterialSet {
    String STILL_WATER_BUCKET = "still_water";

    RemixMaterial atlasMaterial(int layerType);

    RemixMaterial atlasSssMaterial(int layerType);

    RemixMaterial waterMaterial();

    RemixMaterial stillWaterMaterial();

    default RemixMaterial materialForBucket(String bucketKey) {
        boolean sss = bucketKey.endsWith("_sss");
        String baseName = sss
                ? bucketKey.substring(0, bucketKey.length() - 4)
                : bucketKey;
        if ("water".equals(baseName)) {
            return waterMaterial();
        }
        if (STILL_WATER_BUCKET.equals(baseName)) {
            return stillWaterMaterial();
        }
        int layerType = TerrainRenderLayer.type(baseName);
        return sss ? atlasSssMaterial(layerType) : atlasMaterial(layerType);
    }
}
