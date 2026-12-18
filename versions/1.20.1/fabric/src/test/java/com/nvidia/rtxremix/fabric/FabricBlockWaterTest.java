/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockQuadEmitter;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Tag("fabric")
class FabricBlockWaterTest {
    @BeforeAll
    static void bootstrap() {
        FabricBootstrapTest.bootstrap();
    }

    @Test
    void onlyCauldronWaterUsesTheStationaryMaterial() throws Exception {
        // 直接向捕获器提交同一张水纹理，隔离模型选择和窗口初始化。
        var stage = BlockQuadEmitter.class.getDeclaredMethod("stageBakedQuad",
                BakedQuad.class, String.class, BlockState.class, BlockAndTintGetter.class,
                float.class, float.class, float.class);
        stage.setAccessible(true);
        var emitter = BlockQuadEmitter.threadLocal();
        var section = SectionPos.of(0, 0, 0);
        var id = ResourceIds.withDefaultNamespace("block/water_still");
        try (var contents = new SpriteContents(id, new FrameSize(1, 1),
                new NativeImage(1, 1, false), net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.EMPTY)) {
            var sprite = new TextureAtlasSprite(id, contents, 1, 1, 0, 0) {};
            var quad = new BakedQuad(new int[32], -1, Direction.UP, sprite, true);
            emitter.beginSection(section, null, null);
            for (var state : Blocks.WATER_CAULDRON.getStateDefinition().getPossibleStates()) {
                stage.invoke(emitter, quad, "solid", state, null, 0f, 0f, 0f);
            }
            stage.invoke(emitter, quad, "translucent", Blocks.WATER.defaultBlockState(), null, 1f, 0f, 0f);
            var mesh = emitter.finishSection(section).meshData();
            try {
                assertEquals(2, mesh.surfaces().size());
                assertEquals("still_water", mesh.surfaces().getFirst().bucketKey());
                assertEquals(12, mesh.surfaces().getFirst().vertexCount());
                assertEquals("water", mesh.surfaces().getLast().bucketKey());
                assertEquals(4, mesh.surfaces().getLast().vertexCount());
            } finally {
                mesh.release();
            }
        }
    }
}
