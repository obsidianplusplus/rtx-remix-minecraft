/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;




class RemixEntitySubmitterAtlasSurfaceModeTest {

    private static final EntityTextureKey BLOCK_ATLAS =
            EntityTextureKey.of("minecraft", "textures/atlas/blocks.png");
    private static final EntityTextureKey ENTITY_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/entity/creeper/creeper.png");

    @Test
    void ordinaryIceBorrowsTheSameMaterialWhenHeldOrPlaced() {
        for (EntitySurfaceMode captured : new EntitySurfaceMode[] {
                EntitySurfaceMode.CUTOUT, EntitySurfaceMode.TRANSLUCENT}) {
            var mode = RemixEntitySubmitter.atlasSurfaceMode(
                    BLOCK_ATLAS, captured, BlockTextureManager.L_ICE);
            assertEquals(EntitySurfaceMode.ICE, mode);
            assertEquals(BlockTextureManager.layerType("ice"), RemixEntitySubmitter.atlasLayerType(mode));
            assertEquals(captured, RemixEntitySubmitter.atlasSurfaceMode(
                    ENTITY_TEXTURE, captured, BlockTextureManager.L_ICE));
        }
    }

    @Test
    void onlyStainedGlassInTheScaledViewModelUsesTheShorterMeasurementDistance() {
        int stainedGlass = EntityRenderContext.STAINED_GLASS_ITEM;
        int view = InstanceCategoryBit.VIEW_MODEL | InstanceCategoryBit.IGNORE_MOTION_BLUR;
        for (EntitySurfaceMode captured : new EntitySurfaceMode[] {
                EntitySurfaceMode.CUTOUT, EntitySurfaceMode.TRANSLUCENT, EntitySurfaceMode.OPAQUE}) {
            assertEquals(EntitySurfaceMode.VIEW_MODEL_STAINED_GLASS, RemixEntitySubmitter.atlasSurfaceMode(
                    BLOCK_ATLAS, captured, stainedGlass, view));
            assertEquals(captured, RemixEntitySubmitter.atlasSurfaceMode(
                    ENTITY_TEXTURE, captured, stainedGlass, view));
            for (int world : new int[] {0, InstanceCategoryBit.THIRD_PERSON_PLAYER_MODEL,
                    InstanceCategoryBit.HIDDEN | InstanceCategoryBit.THIRD_PERSON_PLAYER_BODY}) {
                assertEquals(captured, RemixEntitySubmitter.atlasSurfaceMode(
                        BLOCK_ATLAS, captured, stainedGlass, world));
            }
        }
        assertEquals(BlockTextureManager.L_TRANS,
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.VIEW_MODEL_STAINED_GLASS));
    }

    @Test
    void firstPersonDoesNotReclassifyOtherTranslucentBlocksOrGlassAlternatives() {
        int view = InstanceCategoryBit.VIEW_MODEL;
        for (int layer : new int[] {BlockTextureManager.L_TRANS, BlockTextureManager.L_GLASS,
                BlockTextureManager.L_ICE, BlockTextureManager.L_CUTOUT, EntityRenderContext.NO_BLOCK_ITEM}) {
            assertEquals(RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS, EntitySurfaceMode.TRANSLUCENT, layer),
                    RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS, EntitySurfaceMode.TRANSLUCENT, layer, view));
        }
        assertEquals(EntitySurfaceMode.EMISSIVE,
                RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS, EntitySurfaceMode.EMISSIVE,
                        EntityRenderContext.STAINED_GLASS_ITEM, view));
    }

    @Test
    void aHeldTranslucentBlockKeepsItsTranslucentSurface() {
        assertEquals(EntitySurfaceMode.TRANSLUCENT,
                RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS,
                        EntitySurfaceMode.TRANSLUCENT, BlockTextureManager.L_TRANS));
    }

    @Test
    void anOrdinaryItemOnTheTranslucentItemLayerFallsBackToCutout() {
        // Minecraft 通过半透明物品层绘制不透明物品，因此图集捕获到 TRANSLUCENT 并不能证明方块半透明。
        assertEquals(EntitySurfaceMode.CUTOUT,
                RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS,
                        EntitySurfaceMode.TRANSLUCENT, EntityRenderContext.NO_BLOCK_ITEM));
        // 通过同一图层绘制的不透明方块物品也一样。
        assertEquals(EntitySurfaceMode.CUTOUT,
                RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS,
                        EntitySurfaceMode.TRANSLUCENT, BlockTextureManager.L_SOLID));
    }

    @Test
    void aHeldClearGlassBlockTakesTheGlassSurfaceWhateverItWasCapturedAs() {
        // 原版通过镂空物品层绘制透明玻璃，地形则为放置的玻璃方块单独使用折射图层。
        for (EntitySurfaceMode captured : new EntitySurfaceMode[] {
                EntitySurfaceMode.CUTOUT, EntitySurfaceMode.TRANSLUCENT}) {
            assertEquals(EntitySurfaceMode.GLASS,
                    RemixEntitySubmitter.atlasSurfaceMode(BLOCK_ATLAS,
                            captured, BlockTextureManager.L_GLASS), captured.name());
        }
    }

    @Test
    void otherAtlasSurfaceModesAreLeftAlone() {
        for (EntitySurfaceMode mode : EntitySurfaceMode.values()) {
            if (mode == EntitySurfaceMode.TRANSLUCENT) {
                continue;
            }
            assertEquals(mode, RemixEntitySubmitter.atlasSurfaceMode(
                    BLOCK_ATLAS, mode, EntityRenderContext.NO_BLOCK_ITEM),
                    mode.name());
        }
    }

    @Test
    void aHeldItemWhoseLitElementIsOutLosesTheAtlasMaterialThatGlows() {
        assertEquals(EntitySurfaceMode.DOUSED,
                RemixEntitySubmitter.dousedSurfaceMode(BLOCK_ATLAS, EntitySurfaceMode.CUTOUT, true));
        assertEquals(EntitySurfaceMode.CUTOUT,
                RemixEntitySubmitter.dousedSurfaceMode(BLOCK_ATLAS, EntitySurfaceMode.CUTOUT, false));
    }

    @Test
    void onlyAnAtlasCutoutIsEverDoused() {
        // 带点燃部件的物品都不属于玻璃或半透明类型，实体纹理则有自己的材质。
        for (EntitySurfaceMode mode : EntitySurfaceMode.values()) {
            if (mode == EntitySurfaceMode.CUTOUT) {
                continue;
            }
            assertEquals(mode, RemixEntitySubmitter.dousedSurfaceMode(BLOCK_ATLAS, mode, true), mode.name());
        }
        assertEquals(EntitySurfaceMode.CUTOUT,
                RemixEntitySubmitter.dousedSurfaceMode(ENTITY_TEXTURE, EntitySurfaceMode.CUTOUT, true));
    }

    @Test
    void aDousedPartBlendsAndBorrowsAsTheCutoutItReplaces() {
        assertEquals(BlockTextureManager.L_CUTOUT,
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.DOUSED));
    }

    @Test
    void texturesOtherThanTheAtlasAreNeverNarrowed() {
        // 恶魂、史莱姆等真正使用半透明实体层的对象必须保留该属性，实体纹理始终不作为玻璃处理。
        assertEquals(EntitySurfaceMode.TRANSLUCENT,
                RemixEntitySubmitter.atlasSurfaceMode(ENTITY_TEXTURE,
                        EntitySurfaceMode.TRANSLUCENT, EntityRenderContext.NO_BLOCK_ITEM));
        assertEquals(EntitySurfaceMode.CUTOUT,
                RemixEntitySubmitter.atlasSurfaceMode(ENTITY_TEXTURE,
                        EntitySurfaceMode.CUTOUT, BlockTextureManager.L_GLASS));
    }

    @Test
    void aHeldBlockBorrowsTheAtlasMaterialItsPlacedCounterpartUses() {
        assertEquals(BlockTextureManager.L_TRANS,
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.TRANSLUCENT));
        assertEquals(BlockTextureManager.layerType("glass"),
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.GLASS));
        assertEquals(BlockTextureManager.L_CUTOUT,
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.CUTOUT));
        assertEquals(BlockTextureManager.L_CUTOUT,
                RemixEntitySubmitter.atlasLayerType(EntitySurfaceMode.OPAQUE));
    }
}
