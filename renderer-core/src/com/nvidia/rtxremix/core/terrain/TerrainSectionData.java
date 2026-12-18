/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.terrain;

import com.nvidia.rtxremix.minecraft.terrain.capture.SectionMeshData;
import com.nvidia.rtxremix.minecraft.light.LightEntry;

import java.util.List;

/**
 * 捕获单个区块区段的几何和连通信息，数据格式不依赖加载器。
 *
 * <p>版本适配器拦截 Minecraft 调用并填充这些数据。此后的存储、差异比较、区块列重建和发布均由共享地形管线负责。</p>
 */
public interface TerrainSectionData extends SectionCapture {
    SectionMeshData meshData();

    long topFaceMask();
    long bottomFaceMask();
    long eastFaceMask();
    long westFaceMask();
    long southFaceMask();
    long northFaceMask();

    long[] opacityBitmap();

    List<LightEntry> lights();
}
