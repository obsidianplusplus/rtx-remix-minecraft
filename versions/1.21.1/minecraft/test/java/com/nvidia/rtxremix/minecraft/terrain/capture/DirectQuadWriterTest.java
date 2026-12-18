/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.resources.ResourceLocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectQuadWriterTest {

    private static final ResourceLocation CUTOUT_SPRITE = ResourceIds.withDefaultNamespace("test/cutout");
    private static final float[] FRONT_POSITIONS = {
            0.0f, 0.0f, 0.0f,
            1.0f, 0.0f, 0.0f,
            1.0f, 1.0f, 0.0f,
            0.0f, 1.0f, 0.0f
    };
    private static final float[] BACK_POSITIONS = {
            0.0f, 1.0f, 0.0f,
            1.0f, 1.0f, 0.0f,
            1.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f
    };
    private static final float[] FRONT_UVS = {
            0.0f, 0.0f,
            1.0f, 0.0f,
            1.0f, 1.0f,
            0.0f, 1.0f
    };
    private static final float[] DISTINCT_BACK_UVS = {
            0.25f, 0.75f,
            0.75f, 0.75f,
            0.75f, 0.25f,
            0.25f, 0.25f
    };

    @Test
    void stillAndAnimatedWaterShareTheTranslucentLayerButKeepSeparateMaterials() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();
        writer.writeStillWaterQuad(FRONT_POSITIONS, FRONT_UVS, 0, 1, 0, 0xFF225588);
        writer.writeFluidQuad(FRONT_POSITIONS, FRONT_UVS, 0, 1, 0, 0xFF225588,
                null, 0, 0, 1, 1, "translucent", null);
        SectionMeshData mesh = writer.buildMeshData();
        try {
            assertEquals(2, mesh.surfaces().size());
            for (String bucket : new String[] {"still_water", "water"}) {
                var water = surface(mesh, bucket);
                assertEquals(ChunkManager.CAT_TRANSLUCENT, water.category());
                assertEquals(4, water.vertexCount());
                assertEquals(0xFF225588, water.vertexBuffer().order(ByteOrder.LITTLE_ENDIAN).getInt(32));
            }
        } finally {
            mesh.release();
        }
    }

    @Test
    void precomputedHashMatchesSectionMeshDataHash() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();

        writeQuad(writer, 0.0f, 0xFF00AA55);
        writeQuad(writer, 1.0f, 0xFF00AA55);

        SectionMeshData meshData = writer.buildMeshData();
        SectionMeshData recomputedHashMeshData = new SectionMeshData(meshData.surfaces());

        assertEquals(recomputedHashMeshData.contentHash(), meshData.contentHash());
    }

    @Test
    void resetClearsPrecomputedHashState() {
        DirectQuadWriter writer = new DirectQuadWriter();

        writer.beginSection();
        writeQuad(writer, 0.0f, 0xFF00AA55);
        int firstHash = writer.buildMeshData().contentHash();

        writer.beginSection();
        writeQuad(writer, 0.0f, 0xFF00AA55);
        int repeatedHash = writer.buildMeshData().contentHash();

        writer.beginSection();
        writeQuad(writer, 0.0f, 0xFF00AA56);
        int changedHash = writer.buildMeshData().contentHash();

        assertEquals(firstHash, repeatedHash);
        assertNotEquals(firstHash, changedHash);
    }

    @Test
    void beginSectionKeepsVerticesSectionLocalAndMarksCanonicalIndices() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection(16, 32, 48);

        writeQuad(writer, 0.0f, 0xFF00AA55);

        SectionMeshData.Surface surface = writer.buildMeshData().surfaces().get(0);
        ByteBuffer vertices = surface.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);

        assertTrue(surface.canonicalQuadIndices());
        assertEquals(0.0f, vertices.getFloat(0));
        assertEquals(0.0f, vertices.getFloat(4));
        assertEquals(0.0f, vertices.getFloat(8));
        assertEquals(1.0f, vertices.getFloat(2 * 64));
        assertEquals(1.0f, vertices.getFloat(2 * 64 + 4));
        assertEquals(0.0f, vertices.getFloat(2 * 64 + 8));
    }

    @Test
    void builtSurfacesExposeExactlyTheirPayload() {
        // 表面缓冲来自 DirectBufferPool，分配容量会向上取整到对应规格，因此可大于实际数据。
        // 计算哈希和上传都读取 position 到 limit 的区间，该区间必须恰好覆盖所有顶点。
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();
        for (int i = 0; i < 5; i++) {
            writeQuad(writer, i, 0xFF00AA55);
        }

        SectionMeshData meshData = writer.buildMeshData();
        try {
            assertEquals(1, meshData.surfaces().size());
            SectionMeshData.Surface surface = meshData.surfaces().get(0);
            ByteBuffer vertices = surface.vertexBuffer();
            assertTrue(vertices.isDirect());
            assertEquals(0, vertices.position());
            assertEquals(20, surface.vertexCount());
            assertEquals(20 * HardcodedVertex.STRIDE, vertices.limit());
            assertTrue(vertices.capacity() >= vertices.limit());
        } finally {
            meshData.release();
        }
    }

    @Test
    void oppositeCutoutFacesCollapseToFirstPlaneAndUvs() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();

        stageCutoutQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        stageCutoutQuad(writer, BACK_POSITIONS, DISTINCT_BACK_UVS, -1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        writer.flushBlock(null);

        SectionMeshData.Surface surface = writer.buildMeshData().surfaces().get(0);
        ByteBuffer vertices = surface.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);

        assertEquals(4, surface.vertexCount());
        assertEquals(6, surface.indexCount());
        for (int vertex = 0; vertex < 4; vertex++) {
            assertEquals(FRONT_UVS[vertex * 2], vertices.getFloat(vertex * 64 + 24));
            assertEquals(FRONT_UVS[vertex * 2 + 1], vertices.getFloat(vertex * 64 + 28));
        }
    }

    @Test
    void sameFacingAndDifferentMaterialCutoutLayersRemainSeparate() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();

        stageCutoutQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        stageCutoutQuad(writer, BACK_POSITIONS, DISTINCT_BACK_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        stageCutoutQuad(writer, BACK_POSITIONS, DISTINCT_BACK_UVS, -1.0f,
                ResourceIds.withDefaultNamespace("test/cutout_overlay"), 0xFFFFFFFF);
        writer.flushBlock(null);

        assertEquals(12, totalVertices(writer.buildMeshData()));
    }

    @Test
    void displacedAndNonCutoutBackfacesRemainSeparate() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();

        float[] displacedBack = BACK_POSITIONS.clone();
        for (int vertex = 0; vertex < 4; vertex++) {
            displacedBack[vertex * 3 + 2] = 0.001f;
        }
        stageCutoutQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        stageCutoutQuad(writer, displacedBack, DISTINCT_BACK_UVS, -1.0f, CUTOUT_SPRITE, 0xFFFFFFFF);
        writer.flushBlock(null);

        stageQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, "solid");
        stageQuad(writer, BACK_POSITIONS, DISTINCT_BACK_UVS, -1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, "solid");
        writer.flushBlock(null);

        assertEquals(16, totalVertices(writer.buildMeshData()));
    }

    @Test
    void iceStaysInItsOwnBlendedBucketAlongsideGlass() {
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();
        for (String layer : new String[] {"glass", "ice", "translucent"}) {
            stageQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, layer);
            writer.flushBlock(null);
        }
        SectionMeshData data = writer.buildMeshData();
        try {
            assertEquals(3, data.surfaces().size());
            assertEquals(ChunkManager.CAT_TRANSLUCENT, surface(data, "ice").category());
            assertEquals(4, surface(data, "ice").vertexCount());
            assertNotEquals(BlockTextureManager.layerType("ice"), BlockTextureManager.L_GLASS);
            assertNotEquals(BlockTextureManager.layerType("ice"), BlockTextureManager.L_TRANS);
        } finally {
            data.release();
        }
    }

    @Test
    void clearGlassBlendsInItsOwnBucket() {
        // 透明玻璃会产生折射，应像原版半透明层一样混合，但不能共用表面。
        // 二者使用不同材质，前者为恒定透射加漫反射边框，后者为带色透射率。
        DirectQuadWriter writer = new DirectQuadWriter();
        writer.beginSection();
        stageQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, "glass");
        writer.flushBlock(null);
        stageQuad(writer, BACK_POSITIONS, DISTINCT_BACK_UVS, -1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, "translucent");
        writer.flushBlock(null);
        stageQuad(writer, FRONT_POSITIONS, FRONT_UVS, 1.0f, CUTOUT_SPRITE, 0xFFFFFFFF, "cutout");
        writer.flushBlock(null);

        SectionMeshData meshData = writer.buildMeshData();
        SectionMeshData.Surface glass = surface(meshData, "glass");
        SectionMeshData.Surface translucent = surface(meshData, "translucent");
        assertEquals(ChunkManager.CAT_TRANSLUCENT, glass.category());
        assertEquals(ChunkManager.CAT_TRANSLUCENT, translucent.category());
        assertEquals(4, glass.vertexCount());
        assertEquals(ChunkManager.CAT_CUTOUT, surface(meshData, "cutout").category());

        assertNotEquals(BlockTextureManager.layerType("translucent"), BlockTextureManager.layerType("glass"),
                "glass needs its own atlas material slot");
        assertTrue(BlockTextureManager.layerType("glass") < BlockTextureManager.LAYER_COUNT);
    }

    private static SectionMeshData.Surface surface(SectionMeshData meshData, String bucketKey) {
        return meshData.surfaces().stream()
                .filter(s -> bucketKey.equals(s.bucketKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no surface for bucket " + bucketKey));
    }

    private static int totalVertices(SectionMeshData meshData) {
        return meshData.surfaces().stream().mapToInt(SectionMeshData.Surface::vertexCount).sum();
    }

    private static void stageCutoutQuad(DirectQuadWriter writer, float[] positions, float[] uvs,
                                        float normalZ, ResourceLocation sprite, int color) {
        stageQuad(writer, positions, uvs, normalZ, sprite, color, "cutout");
    }

    private static void stageQuad(DirectQuadWriter writer, float[] positions, float[] uvs,
                                  float normalZ, ResourceLocation sprite, int color, String layer) {
        writer.stageQuad(positions, uvs,
                0.0f, 0.0f, normalZ,
                color, sprite,
                0.0f, 0.0f, 1.0f, 1.0f,
                layer);
    }

    private static void writeQuad(DirectQuadWriter writer, float xOffset, int color) {
        float[] positions = {
                xOffset, 0.0f, 0.0f,
                xOffset + 1.0f, 0.0f, 0.0f,
                xOffset + 1.0f, 1.0f, 0.0f,
                xOffset, 1.0f, 0.0f
        };
        float[] uvs = {
                0.0f, 0.0f,
                1.0f, 0.0f,
                1.0f, 1.0f,
                0.0f, 1.0f
        };
        writer.writeFluidQuad(positions, uvs,
                0.0f, 0.0f, 1.0f,
                color, null,
                0.0f, 0.0f, 1.0f, 1.0f,
                "solid", null);
    }
}
