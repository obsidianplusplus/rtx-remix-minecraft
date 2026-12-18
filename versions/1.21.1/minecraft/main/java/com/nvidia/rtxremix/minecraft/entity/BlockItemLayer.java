/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.terrain.capture.BlockQuadEmitter;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;

/** 将物品的实际方块类型记录到捕获的部件中。物品和地形使用同一图集，不能依靠纹理名判断。 */
public final class BlockItemLayer {
    private BlockItemLayer() {}

    public static int classify(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return EntityRenderContext.NO_BLOCK_ITEM;
        Block block = item.getBlock();
        int layer = BlockTextureManager.layerType(BlockQuadEmitter.classifyBlockLayer(block.defaultBlockState()));
        if (layer == BlockTextureManager.L_TRANS
                && (block instanceof StainedGlassBlock || block instanceof StainedGlassPaneBlock)) {
            return EntityRenderContext.STAINED_GLASS_ITEM;
        }
        return layer;
    }
}
