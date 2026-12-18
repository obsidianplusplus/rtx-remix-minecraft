/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.core.terrain.TerrainSectionData;
import com.nvidia.rtxremix.core.terrain.TerrainTexturePolicy;
import com.nvidia.rtxremix.minecraft.light.LightEntry;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;
import com.nvidia.rtxremix.minecraft.terrain.capture.DirectQuadWriter;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionMeshData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;

/** 每个原版编译线程复用一个写入器，区段成功后才分配由队列持有的直接缓冲区。 */
public final class TerrainSectionCapture {
    private static final ThreadLocal<TerrainSectionCapture> LOCAL = new ThreadLocal<>();

    private final DirectQuadWriter writer = new DirectQuadWriter();
    private final TerrainQuads quads = new TerrainQuads(writer);
    private final List<LightEntry> lights = new ArrayList<>();
    private BlockDataQueue.CaptureToken token;
    private TerrainTexturePolicy textures;
    private FluidStateModelSet fluidModels;
    private SectionPos section;
    private BlockState currentBlock;
    private Opacity opacity;

    private TerrainSectionCapture() {}

    public static void begin(SectionPos section, BlockDataQueue.CaptureToken token, FluidStateModelSet fluids) {
        if (token == null) return;
        TerrainSectionCapture capture = LOCAL.get();
        if (capture == null) {
            capture = new TerrainSectionCapture();
            LOCAL.set(capture);
        }
        capture.section = section;
        capture.token = token;
        capture.fluidModels = fluids;
        capture.textures = TerrainCapture26.textures();
        capture.opacity = new Opacity();
        capture.writer.beginSection(section.minBlockX(), section.minBlockY(), section.minBlockZ());
    }

    public static void block(BlockPos pos, BlockState state) {
        TerrainSectionCapture capture = LOCAL.get();
        if (capture == null || capture.token == null) return;
        capture.writer.flushBlock(capture.textures);
        capture.currentBlock = state;
        capture.opacity.visit(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state.isSolidRender());
        if (state.getLightEmission() > 0) TerrainLights.collect(capture.lights, pos, state);
    }

    public static void quad(float x, float y, float z, BakedQuad quad, int color,
                            ChunkSectionLayer layer, boolean fluid) {
        TerrainSectionCapture capture = LOCAL.get();
        if (capture == null || capture.currentBlock == null) return;
        capture.quads.write(capture.section, capture.currentBlock, capture.fluidModels, capture.textures,
                x, y, z, quad, color, layer, fluid);
    }

    public static void finish(boolean success) {
        TerrainSectionCapture capture = LOCAL.get();
        if (capture == null || capture.token == null) return;
        try {
            capture.writer.flushBlock(capture.textures);
            if (success) {
                SectionPos pos = capture.section;
                Section data = new Section(pos.x(), pos.y(), pos.z(), capture.opacity,
                        List.copyOf(capture.lights), capture.writer.buildMeshData());
                // enqueue 接管唯一的网格引用，即使卸载已使代次失效也由队列负责归还。
                BlockDataQueue.enqueue(data, capture.token);
            }
        } finally {
            capture.lights.clear();
            capture.currentBlock = null;
            capture.opacity = null;
            capture.section = null;
            capture.fluidModels = null;
            capture.textures = null;
            capture.token = null;
        }
    }

    /** 每个方块一位，边界上每 2×2 个方块共用一个开放位。 */
    static final class Opacity {
        final long[] bits = new long[64];
        long top, bottom, east, west, south, north;

        void visit(int x, int y, int z, boolean opaque) {
            if (opaque) {
                int bit = (y << 8) | (z << 4) | x;
                bits[bit >>> 6] |= 1L << (bit & 63);
                return;
            }
            if (y == 15) top |= cell(x, z);
            if (y == 0) bottom |= cell(x, z);
            if (x == 15) east |= cell(z, y);
            if (x == 0) west |= cell(z, y);
            if (z == 15) south |= cell(x, y);
            if (z == 0) north |= cell(x, y);
        }

        private static long cell(int x, int y) {
            return 1L << ((y >> 1) * 8 + (x >> 1));
        }
    }

    private record Section(int sectionX, int sectionY, int sectionZ, Opacity opacity,
                           List<LightEntry> lights, SectionMeshData meshData) implements TerrainSectionData {
        @Override public long[] opacityBitmap() { return opacity.bits; }
        @Override public long topFaceMask() { return opacity.top; }
        @Override public long bottomFaceMask() { return opacity.bottom; }
        @Override public long eastFaceMask() { return opacity.east; }
        @Override public long westFaceMask() { return opacity.west; }
        @Override public long southFaceMask() { return opacity.south; }
        @Override public long northFaceMask() { return opacity.north; }

        @Override
        public long estimatedQueueBytes() {
            long bytes = 128L + Long.BYTES * opacity.bits.length + 192L * lights.size();
            for (SectionMeshData.Surface surface : meshData.surfaces()) {
                bytes += 64L + surface.vertexBuffer().capacity();
            }
            return bytes;
        }
    }
}
