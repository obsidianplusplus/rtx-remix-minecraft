/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.minecraft.terrain.capture.SectionBlockData;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/** 共享地形采集使用的加载器渲染扩展。 */
public final class MinecraftTerrainHooks {
    @FunctionalInterface
    public interface BlockQuadOutput {
        void emit(BakedQuad quad, String renderLayer);
    }

    /** 由调用方持有并复用的流体绘制结果。 */
    public static final class FluidVisuals {
        private TextureAtlasSprite still;
        private TextureAtlasSprite flowing;
        private int color;

        public TextureAtlasSprite still() {
            return still;
        }

        public TextureAtlasSprite flowing() {
            return flowing;
        }

        public int color() {
            return color;
        }

        public void set(TextureAtlasSprite still, TextureAtlasSprite flowing, int color) {
            this.still = still;
            this.flowing = flowing;
            this.color = color;
        }
    }

    public interface Hooks {
        /** 判断模型是否依赖加载器扩展的模型渲染路径。 */
        boolean isCustomBlockModel(BakedModel model);

        /** 返回自定义模型的四边形，未使用该路径时返回空值。 */
        default List<SectionBlockData.BlockQuad> emitCustomBlock(
                BakedModel model,
                BlockAndTintGetter world,
                BlockState state,
                BlockPos pos,
                Supplier<RandomSource> random,
                Predicate<Direction> cullTest) {
            return null;
        }

        /** 逐个转发加载器模型的四边形，不为每个面分配中间对象。 */
        default boolean emitCustomBlockDirect(
                BakedModel model,
                BlockAndTintGetter world,
                BlockState state,
                BlockPos pos,
                Supplier<RandomSource> random,
                Predicate<Direction> cullTest,
                BlockQuadOutput output) {
            return false;
        }

        /** 向调用方的缓冲区写入流体外观信息，避免跨调用保留引用。 */
        boolean fluidVisuals(
                BlockAndTintGetter world,
                BlockPos pos,
                FluidState state,
                boolean resolveColor,
                FluidVisuals output);

        int fluidColor(BlockAndTintGetter world, BlockPos pos, FluidState state);
    }

    private static volatile Hooks hooks;

    private MinecraftTerrainHooks() {
    }

    public static void install(Hooks value) {
        hooks = Objects.requireNonNull(value, "value");
    }

    public static boolean isCustomBlockModel(BakedModel model) {
        Hooks value = hooks;
        return value != null && value.isCustomBlockModel(model);
    }

    public static List<SectionBlockData.BlockQuad> emitCustomBlock(
            BakedModel model,
            BlockAndTintGetter world,
            BlockState state,
            BlockPos pos,
            Supplier<RandomSource> random,
            Predicate<Direction> cullTest) {
        Hooks value = hooks;
        return value == null
                ? null
                : value.emitCustomBlock(model, world, state, pos, random, cullTest);
    }

    public static boolean emitCustomBlockDirect(
            BakedModel model,
            BlockAndTintGetter world,
            BlockState state,
            BlockPos pos,
            Supplier<RandomSource> random,
            Predicate<Direction> cullTest,
            BlockQuadOutput output) {
        Hooks value = hooks;
        return value != null
                && value.emitCustomBlockDirect(
                        model, world, state, pos, random, cullTest, output);
    }

    public static boolean fluidVisuals(
            BlockAndTintGetter world,
            BlockPos pos,
            FluidState state,
            boolean resolveColor,
            FluidVisuals output) {
        Hooks value = hooks;
        return value != null
                && value.fluidVisuals(world, pos, state, resolveColor, output);
    }

    public static int fluidColor(
            BlockAndTintGetter world, BlockPos pos, FluidState state, int fallback) {
        Hooks value = hooks;
        return value == null ? fallback : value.fluidColor(world, pos, state);
    }
}
