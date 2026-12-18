/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.core.terrain.TerrainTexturePolicy;
import com.nvidia.rtxremix.minecraft.terrain.capture.DirectQuadWriter;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.joml.Vector3fc;

/** 读取原版已经剔除和染色的四边形。保留局部坐标，世界原点由 ChunkManager 在提交时统一处理。 */
final class TerrainQuads {
    private final DirectQuadWriter writer;
    private final float[] positions = new float[12];
    private final float[] uv = new float[8];
    private float nx, ny, nz;

    TerrainQuads(DirectQuadWriter writer) {
        this.writer = writer;
    }

    void write(SectionPos section, BlockState state, FluidStateModelSet fluids, TerrainTexturePolicy textures,
               float x, float y, float z, BakedQuad quad, int color, ChunkSectionLayer layer, boolean fluid) {
        unpack(x, y, z, quad);
        // 原版只将 RGB 写入区段缓冲区，亮度和环境光遮蔽由 Remix 的光照计算替代。
        color |= 0xff000000;
        if (fluid) {
            Fluid type = state.getFluidState().getType();
            // 26.4.1 的静水和流水共用一种 Fluid，高度和流向保存在 FluidState 上。
            if (type == Fluids.WATER) {
                water(section.minBlockX(), section.minBlockY(), section.minBlockZ(), color, false);
            } else {
                // FluidRenderer 创建的 BakedQuad 没有 MaterialInfo。用本次编译的流体模型恢复图集边界。
                TextureAtlasSprite sprite = fluidSprite(fluids.get(state.getFluidState()));
                writer.writeFluidQuad(positions, uv, nx, ny, nz, color, sprite.contents().name(),
                        sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1(), layer.label(), textures);
            }
            return;
        }
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        Identifier id = sprite.contents().name();
        if (isWaterSprite(id)) {
            water(section.minBlockX(), section.minBlockY(), section.minBlockZ(), color,
                    state.getBlock() == Blocks.WATER_CAULDRON);
            return;
        }
        // 透明玻璃和普通冰使用共享材质中的折射和粗糙度设置，染色玻璃继续沿用原版分层。
        String material = state.getBlock() == Blocks.GLASS || state.getBlock() == Blocks.GLASS_PANE
                ? "glass" : state.getBlock() == Blocks.ICE ? "ice" : layer.label();
        writer.stageQuad(positions, uv, nx, ny, nz, color, id,
                sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1(), material);
    }

    static boolean isWaterSprite(Identifier id) {
        return "minecraft".equals(id.getNamespace())
                && ("block/water_still".equals(id.getPath()) || "block/water_flow".equals(id.getPath()));
    }

    void unpack(float x, float y, float z, BakedQuad quad) {
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            positions[3 * v] = x + p.x();
            positions[3 * v + 1] = y + p.y();
            positions[3 * v + 2] = z + p.z();
            long packed = quad.packedUV(v);
            uv[2 * v] = UVPair.unpackU(packed);
            uv[2 * v + 1] = UVPair.unpackV(packed);
        }
        // 对角线叉积同时考虑水面的四个高度，反面绕序也会自然得到反向法线。
        float ax = positions[6] - positions[0], ay = positions[7] - positions[1], az = positions[8] - positions[2];
        float bx = positions[9] - positions[3], by = positions[10] - positions[4], bz = positions[11] - positions[5];
        nx = ay * bz - az * by;
        ny = az * bx - ax * bz;
        nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length > 1.0e-7f) {
            nx /= length;
            ny /= length;
            nz /= length;
        } else {
            nx = quad.direction().getStepX();
            ny = quad.direction().getStepY();
            nz = quad.direction().getStepZ();
        }
    }

    void water(int baseX, int baseY, int baseZ, int color, boolean still) {
        if (still) {
            writer.writeStillWaterQuad(positions, uv, nx, ny, nz, color);
            return;
        }
        // 先对区段原点取余，再加顶点偏移，防止世界边界处的单精度舍入抹去波纹。
        double tile = BlockTextureManager.getWaterTileSize();
        float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        boolean horizontal = ay >= ax && ay >= az;
        boolean sideX = !horizontal && ax >= az;
        double u0 = (sideX ? baseZ : baseX) % tile;
        double v0 = (horizontal ? baseZ : baseY) % tile;
        for (int i = 0; i < 4; i++) {
            uv[2 * i] = (float) ((u0 + positions[3 * i + (sideX ? 2 : 0)]) / tile);
            uv[2 * i + 1] = (float) ((v0 + positions[3 * i + (horizontal ? 2 : 1)]) / tile);
        }
        writer.writeFluidQuad(positions, uv, nx, ny, nz, color, null, 0, 0, 1, 1, "translucent", null);
    }

    private TextureAtlasSprite fluidSprite(FluidModel model) {
        float u = (uv[0] + uv[2] + uv[4] + uv[6]) * 0.25f;
        float v = (uv[1] + uv[3] + uv[5] + uv[7]) * 0.25f;
        TextureAtlasSprite still = model.stillMaterial().sprite();
        if (contains(still, u, v)) return still;
        if (model.overlayMaterial() != null) {
            TextureAtlasSprite overlay = model.overlayMaterial().sprite();
            if (contains(overlay, u, v)) return overlay;
        }
        return model.flowingMaterial().sprite();
    }

    private static boolean contains(TextureAtlasSprite sprite, float u, float v) {
        return u >= sprite.getU0() && u <= sprite.getU1() && v >= sprite.getV0() && v <= sprite.getV1();
    }
}
