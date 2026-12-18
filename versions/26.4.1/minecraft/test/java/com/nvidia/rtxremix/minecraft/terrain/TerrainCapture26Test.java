/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.core.terrain.TerrainCategory;
import com.nvidia.rtxremix.core.terrain.TerrainMaterialSet;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;
import com.nvidia.rtxremix.minecraft.terrain.capture.DirectQuadWriter;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionMeshData;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class TerrainCapture26Test {
    @AfterEach
    void release() {
        TerrainSectionCapture.finish(false);
        BlockDataQueue.clear();
    }

    @Test
    void waterKeepsFractionalPositionNormalAndTintNearWorldBorder() {
        DirectQuadWriter writer = new DirectQuadWriter();
        TerrainQuads quads = new TerrainQuads(writer);
        writer.beginSection();
        quads.unpack(2.25f, 3, 4, top());
        quads.water(29_999_984, -16, -29_999_984, 0xff123456, false);
        SectionMeshData data = writer.buildMeshData();
        try {
            SectionMeshData.Surface surface = data.surfaces().getFirst();
            assertEquals("water", surface.bucketKey());
            assertEquals(TerrainCategory.TRANSLUCENT, surface.category());
            assertEquals(4, surface.vertexCount());
            assertEquals(6, surface.indexCount());
            ByteBuffer vertex = surface.vertexBuffer();
            assertEquals(2.25f, vertex.getFloat(0));
            assertEquals(3.875f, vertex.getFloat(4));
            assertEquals(4f, vertex.getFloat(8));
            assertEquals(1f, vertex.getFloat(16));
            assertEquals(0.625f, vertex.getFloat(24), 1e-6f);
            assertEquals(0.1f, vertex.getFloat(64 + 28) - vertex.getFloat(28), 1e-6f);
            assertEquals(0xff123456, vertex.getInt(32));
        } finally {
            data.release();
            writer.releaseBuffers();
        }
        assertThrows(IllegalStateException.class, data::surfaces);
    }

    @Test
    void cauldronWaterUsesUnanimatedMaterialAndOriginalUvs() {
        assertTrue(TerrainQuads.isWaterSprite(Identifier.parse("minecraft:block/water_still")));
        assertTrue(TerrainQuads.isWaterSprite(Identifier.parse("minecraft:block/water_flow")));
        assertFalse(TerrainQuads.isWaterSprite(Identifier.parse("example:block/water_flow")));
        assertFalse(TerrainQuads.isWaterSprite(Identifier.parse("minecraft:block/cauldron_side")));
        DirectQuadWriter writer = new DirectQuadWriter();
        TerrainQuads quads = new TerrainQuads(writer);
        writer.beginSection();
        quads.unpack(0, 0, 0, top());
        quads.water(0, 32, 0, -1, true);
        SectionMeshData data = writer.buildMeshData();
        try {
            SectionMeshData.Surface surface = data.surfaces().getFirst();
            assertEquals(TerrainMaterialSet.STILL_WATER_BUCKET, surface.bucketKey());
            assertEquals(0.25f, surface.vertexBuffer().getFloat(24));
            assertEquals(0.75f, surface.vertexBuffer().getFloat(28));
        } finally {
            data.release();
            writer.releaseBuffers();
        }
    }

    @Test
    void captureOnlyPublishesSuccessfulTasksForCurrentWorldAndLoadedChunk() {
        SectionPos section = SectionPos.of(-3, 4, 7);
        BlockDataQueue.CaptureToken original = BlockDataQueue.beginCapture(-3, 7);
        TerrainSectionCapture.begin(section, original, null);
        TerrainSectionCapture.finish(false);
        assertEquals(0, BlockDataQueue.pendingCount());

        BlockDataQueue.markChunkUnloaded(-3, 7);
        TerrainSectionCapture.begin(section, original, null);
        TerrainSectionCapture.finish(true);
        assertEquals(0, BlockDataQueue.pendingCount());

        TerrainSectionCapture.begin(section, BlockDataQueue.beginCapture(-3, 7), null);
        BlockDataQueue.clear();
        TerrainSectionCapture.finish(true);
        assertEquals(0, BlockDataQueue.pendingCount());

        TerrainSectionCapture.begin(section, BlockDataQueue.beginCapture(-3, 7), null);
        TerrainSectionCapture.finish(true);
        TerrainSectionCapture.finish(true);
        var captures = new ArrayList<BlockDataQueue.QueuedCapture>();
        assertEquals(1, BlockDataQueue.drain(captures));
        var capture = captures.getFirst().data();
        try {
            assertEquals(-3, capture.sectionX());
            assertEquals(4, capture.sectionY());
            assertEquals(7, capture.sectionZ());
            assertTrue(capture.meshData().isEmpty());
        } finally {
            capture.release();
        }
    }

    @Test
    void opacityMatchesColumnFloodFaceOrderAndVoxelBits() {
        var mask = new TerrainSectionCapture.Opacity();
        mask.visit(15, 15, 15, true);
        assertEquals(Long.MIN_VALUE, mask.bits[63]);
        assertEquals(0, mask.top);
        mask.visit(0, 15, 0, false);
        mask.visit(15, 0, 15, false);
        assertEquals(1L, mask.top);
        assertEquals(Long.MIN_VALUE, mask.bottom);
        assertEquals(1L << 56, mask.west);
        assertEquals(1L << 56, mask.north);
        assertEquals(1L << 7, mask.east);
        assertEquals(1L << 7, mask.south);
    }

    private static BakedQuad top() {
        // 原版 FluidRenderer 的流体面没有 MaterialInfo，四个顶点按向上法线排列。
        return new BakedQuad(new Vector3f(0, 0.875f, 0), new Vector3f(0, 0.875f, 1),
                new Vector3f(1, 0.875f, 1), new Vector3f(1, 0.875f, 0),
                UVPair.pack(0.25f, 0.75f), UVPair.pack(0.25f, 1),
                UVPair.pack(0.5f, 1), UVPair.pack(0.5f, 0.75f), null, null);
    }
}
