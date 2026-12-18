/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.MinecraftTerrainHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.material.FluidState;

/** 复用原版烘焙模型和流体渲染器在资源重载时更新的纹理，区块线程无需查询图集。 */
public final class FabricTerrainHooks implements MinecraftTerrainHooks.Hooks {
    @Override
    public boolean isCustomBlockModel(BakedModel model) {
        return false;
    }

    @Override
    public boolean fluidVisuals(
            BlockAndTintGetter world,
            BlockPos pos,
            FluidState state,
            boolean resolveColor,
            MinecraftTerrainHooks.FluidVisuals output) {
        var renderer = Minecraft.getInstance().getBlockRenderer().liquidBlockRenderer;
        var sprites = state.is(FluidTags.LAVA) ? renderer.lavaIcons : renderer.waterIcons;
        output.set(sprites[0], sprites[1], resolveColor ? fluidColor(world, pos, state) : 0);
        return true;
    }

    @Override
    public int fluidColor(BlockAndTintGetter world, BlockPos pos, FluidState state) {
        return state.is(FluidTags.LAVA) ? 0xFFFFFF : BiomeColors.getAverageWaterColor(world, pos);
    }
}
