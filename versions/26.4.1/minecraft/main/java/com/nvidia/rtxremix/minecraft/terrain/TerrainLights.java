/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.light.LightEntry;
import com.nvidia.rtxremix.minecraft.light.LightEntry.ColorOverride;
import com.nvidia.rtxremix.minecraft.light.LightPower;
import com.nvidia.rtxremix.minecraft.light.LightPowerPolicy;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** 复用内置球形光源的尺寸、偏移和功率。未列出的方块仍可使用图集自发光。 */
final class TerrainLights {
    private static final ColorOverride SOUL = ColorOverride.of(0.05f, 0.2f, 1f);
    private static final ColorOverride FIRE = ColorOverride.of(1f, 0.1f, 0.05f);
    private static final ColorOverride REDSTONE = ColorOverride.of(1f, 0.15f, 0.02f);
    private static final ColorOverride COPPER = ColorOverride.of(0.12f, 1f, 0.58f);
    private static final ColorOverride CRYSTAL = ColorOverride.of(0.65f, 0.35f, 1f);
    private static final ColorOverride CONDUIT = ColorOverride.of(0.45f, 0.9f, 1f);
    private static final ColorOverride WHITE = ColorOverride.of(1f, 1f, 1f);
    private static final float[][] CANDLES = {
        {0.5f, 0.5f, 0.5f},
        {0.375f, 0.44f, 0.5f, 0.625f, 0.5f, 0.44f},
        {0.5f, 0.313f, 0.625f, 0.375f, 0.44f, 0.5f, 0.56f, 0.5f, 0.44f},
        {0.44f, 0.313f, 0.56f, 0.625f, 0.44f, 0.56f, 0.375f, 0.44f, 0.375f, 0.56f, 0.5f, 0.375f}
    };

    private TerrainLights() {}

    static void collect(List<LightEntry> out, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        boolean wall = block == Blocks.WALL_TORCH || block == Blocks.SOUL_WALL_TORCH
                || block == Blocks.REDSTONE_WALL_TORCH || block == Blocks.COPPER_WALL_TORCH;
        if (wall || block == Blocks.TORCH || block == Blocks.SOUL_TORCH
                || block == Blocks.REDSTONE_TORCH || block == Blocks.COPPER_TORCH) {
            ColorOverride color = block == Blocks.SOUL_TORCH || block == Blocks.SOUL_WALL_TORCH ? SOUL
                    : block == Blocks.REDSTONE_TORCH || block == Blocks.REDSTONE_WALL_TORCH ? REDSTONE
                    : block == Blocks.COPPER_TORCH || block == Blocks.COPPER_WALL_TORCH ? COPPER
                    : LightPower.TORCH_COLOR;
            float x = 0.5f, z = 0.5f;
            if (wall) {
                Direction facing = state.getValue(WallTorchBlock.FACING).getOpposite();
                x += 0.27f * facing.getStepX();
                z += 0.27f * facing.getStepZ();
            }
            sphere(out, state, pos, 0, x, wall ? 0.92f : 0.7f, z,
                    block == Blocks.REDSTONE_TORCH ? 0.064f : LightPower.TORCH_RADIUS, color, LightPower.TORCH_SCALE);
        } else if (block == Blocks.CAMPFIRE || block == Blocks.SOUL_CAMPFIRE) {
            sphere(out, state, pos, 0, 0.5f, 0.5f, 0.5f, 0.25f,
                    block == Blocks.CAMPFIRE ? FIRE : SOUL, 7.5f);
        } else if (block == Blocks.CONDUIT || block == Blocks.LIGHT) {
            boolean conduit = block == Blocks.CONDUIT;
            sphere(out, state, pos, 0, 0.5f, 0.5f, 0.5f,
                    conduit ? 0.1875f : 0.2f, conduit ? CONDUIT : WHITE, 5f);
        } else if (block == Blocks.AMETHYST_CLUSTER || block == Blocks.LARGE_AMETHYST_BUD
                || block == Blocks.MEDIUM_AMETHYST_BUD || block == Blocks.SMALL_AMETHYST_BUD) {
            int height = block == Blocks.AMETHYST_CLUSTER ? 7 : block == Blocks.LARGE_AMETHYST_BUD ? 5
                    : block == Blocks.MEDIUM_AMETHYST_BUD ? 4 : 3;
            float radius = switch (height) {
                case 7 -> 0.18f;
                case 5 -> 0.13f;
                case 4 -> 0.1f;
                default -> 0.08f;
            };
            Direction facing = state.getValue(BlockStateProperties.FACING);
            float offset = 0.5f - height / 32f;
            sphere(out, state, pos, 0, 0.5f - facing.getStepX() * offset, 0.5f - facing.getStepY() * offset,
                    0.5f - facing.getStepZ() * offset, radius, CRYSTAL, 10f);
        } else if (block instanceof CandleBlock) {
            float[] offsets = CANDLES[state.getValue(CandleBlock.CANDLES) - 1];
            for (int i = 0; i < offsets.length; i += 3) {
                sphere(out, state, pos, i / 3, offsets[i], offsets[i + 1], offsets[i + 2],
                        0.024f, LightPower.TORCH_COLOR, 15f);
            }
        } else if (block instanceof CandleCakeBlock) {
            sphere(out, state, pos, 0, 0.5f, 1f, 0.5f, 0.032f, LightPower.TORCH_COLOR, 15f);
        }
    }

    private static void sphere(List<LightEntry> out, BlockState state, BlockPos pos, int index,
                               float x, float y, float z, float radius, ColorOverride color, float scale) {
        Block block = state.getBlock();
        String name = block instanceof CandleBlock ? "candles" : block instanceof CandleCakeBlock
                ? "candle_cakes" : BuiltInRegistries.BLOCK.getKey(block).getPath();
        int level = state.getLightEmission();
        BlockLightKey key = new BlockLightKey(pos.asLong(), "rtxremix:" + name + ".json", index);
        out.add(LightEntry.sphere(key, level, BuiltInRegistries.BLOCK.getId(block),
                (double) pos.getX() + x, (double) pos.getY() + y, (double) pos.getZ() + z, radius,
                color, level * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL * scale, LightEntry.defaultVolumetricRadianceScale()));
    }
}
