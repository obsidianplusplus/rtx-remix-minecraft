/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.core.terrain.TerrainSectionData;
import com.nvidia.rtxremix.minecraft.light.LightEntry;
import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;

/** 单个区块区段捕获的方块几何和可见性数据。 */
public record SectionBlockData(
    SectionPos sectionPos,
    SectionMeshData meshData,
    List<LightEntry> lights,
    /** 顶面 y=15 的 64 位开放掩码，每一位代表面上的一个采样区域。 */
    long topFaceMask,
    /** 底面 y=0 的开放掩码，与顶面使用相同的分区方式。 */
    long bottomFaceMask,
    /** 东面 x=15 的开放掩码。 */
    long eastFaceMask,
    /** 西面 x=0 的开放掩码。 */
    long westFaceMask,
    /** 南面 z=15 的开放掩码。 */
    long southFaceMask,
    /** 北面 z=0 的开放掩码。 */
    long northFaceMask,
    /** 16×16×16 遮光体素，每个方块占一位，使用 64 个长整数。 */
    long[] opacityBitmap
) implements TerrainSectionData {
    @Override
    public int sectionX() {
        return sectionPos.getX();
    }

    @Override
    public int sectionY() {
        return sectionPos.getY();
    }

    @Override
    public int sectionZ() {
        return sectionPos.getZ();
    }

    @Override
    public long estimatedQueueBytes() {
        long bytes = 128L;
        if (opacityBitmap != null) bytes += (long) opacityBitmap.length * Long.BYTES;
        if (lights != null) bytes += (long) lights.size() * 128L;
        if (meshData != null) {
            for (SectionMeshData.Surface surface : meshData.surfaces()) {
                bytes += 64L + surface.vertexBuffer().capacity();
            }
        }
        return Math.max(bytes, 1L);
    }

    /** 捕获的四边形，顶点颜色已携带方块染色。 */
    public record BlockQuad(
        float[] positions,
        float[] uvs,
        float nx, float ny, float nz,
        int color,
        int colorIndex,
        ResourceLocation spriteId,
        float spriteU0, float spriteV0,
        float spriteU1, float spriteV1,
        String renderLayer,
        boolean isOverlay,
        boolean isFluid
    ) {}
}
