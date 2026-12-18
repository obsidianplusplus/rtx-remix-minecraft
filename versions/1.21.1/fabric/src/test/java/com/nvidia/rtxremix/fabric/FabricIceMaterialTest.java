/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.terrain.capture.BlockQuadEmitter;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Tag("fabric")
class FabricIceMaterialTest {
    @Test
    void onlyRegularIceUsesTheFrostedLayer() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        assertEquals("ice", BlockQuadEmitter.classifyBlockLayer(Blocks.ICE.defaultBlockState()));
        assertEquals("solid", BlockQuadEmitter.classifyBlockLayer(Blocks.PACKED_ICE.defaultBlockState()));
        assertEquals("solid", BlockQuadEmitter.classifyBlockLayer(Blocks.BLUE_ICE.defaultBlockState()));
        assertEquals("glass", BlockQuadEmitter.classifyBlockLayer(Blocks.GLASS.defaultBlockState()));
        assertEquals("glass", BlockQuadEmitter.classifyBlockLayer(Blocks.GLASS_PANE.defaultBlockState()));
        assertEquals("translucent", BlockQuadEmitter.classifyBlockLayer(Blocks.BLUE_STAINED_GLASS.defaultBlockState()));
    }
}
