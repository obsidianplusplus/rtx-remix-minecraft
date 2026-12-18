/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.entity.BlockItemLayer;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockQuadEmitter;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Tag("fabric")
class FabricStainedGlassItemTest {
    @Test
    void stainedGlassAndPaneAreTaggedOnlyForItemCapture() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        for (Block block : new Block[] {Blocks.RED_STAINED_GLASS, Blocks.BLUE_STAINED_GLASS_PANE,
                Blocks.WHITE_STAINED_GLASS, Blocks.BLACK_STAINED_GLASS_PANE}) {
            assertEquals("translucent", BlockQuadEmitter.classifyBlockLayer(block.defaultBlockState()));
            assertEquals(EntityRenderContext.STAINED_GLASS_ITEM, BlockItemLayer.classify(new ItemStack(block)));
        }
        for (Block block : new Block[] {Blocks.SLIME_BLOCK, Blocks.HONEY_BLOCK, Blocks.TINTED_GLASS,
                Blocks.GLASS, Blocks.GLASS_PANE, Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE}) {
            int terrain = BlockTextureManager.layerType(BlockQuadEmitter.classifyBlockLayer(block.defaultBlockState()));
            assertEquals(terrain, BlockItemLayer.classify(new ItemStack(block)), block.toString());
        }
    }
}
