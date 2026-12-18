/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.PatternCanvasRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEXTURE_ARG_NONE;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEXTURE_ARG_TEXTURE;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEXTURE_ARG_TFACTOR;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEXTURE_ARG_VERTEX_COLOR;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEX_OP_MODULATE;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.RT_TEX_OP_SELECT_ARG1;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.VK_BLEND_FACTOR_SRC_ALPHA;
import static com.nvidia.rtxremix.InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;




/**
 * 验证染色长方体实例的混合状态。长方体网格烘焙时为白色，
 * 染色旗帜底布、图案贴花和彩色生物都只能通过这些扩展获得颜色。
 */
class RemixEntitySubmitterBlendTest {

    private static final EntityTextureKey BANNER_ATLAS =
            EntityTextureKey.of("minecraft", "textures/atlas/banner_patterns.png");
    private static final EntityTextureKey CREEPER =
            EntityTextureKey.of("minecraft", "textures/entity/creeper/creeper.png");
    private static final EntityTextureKey BLOCK_ATLAS =
            EntityTextureKey.of("minecraft", "textures/atlas/blocks.png");
    private static final int WHITE = 0xFFFFFFFF;
    private static final int TINT = 0xFF3366CC;

    // 构造器会把提交器注册为静态图集上传目标。每个测试都应新建自己的提交器并关闭它，避免留下可达引用。
    private RemixEntitySubmitter submitter;

    @BeforeEach
    void createSubmitter() {
        submitter = new RemixEntitySubmitter(
                null,
                null,
                EntityTestAdapters.NO_TEXTURES,
                EntityTestAdapters.NO_PLATFORM,
                new RenderOrigin((ox, oy, oz) -> ErrorCode.SUCCESS));
    }

    @AfterEach
    void closeSubmitter() {
        submitter.close();
    }

    @Test
    void theBaseIsOpaqueTextureTimesTintWithTheTexturesOwnAlpha() {
        InstanceInfoBlendEXT ext = RemixEntitySubmitter.canvasBaseBlend(TINT);

        assertEquals(RT_TEXTURE_ARG_TEXTURE, ext.textureColorArg1Source);
        assertEquals(RT_TEXTURE_ARG_TFACTOR, ext.textureColorArg2Source);
        assertEquals(RT_TEX_OP_MODULATE, ext.textureColorOperation);
        // 覆盖率只由精灵决定。染色值中的 alpha 不能使布料变得更透明。
        assertEquals(RT_TEXTURE_ARG_TEXTURE, ext.textureAlphaArg1Source);
        assertEquals(RT_TEXTURE_ARG_NONE, ext.textureAlphaArg2Source);
        assertEquals(RT_TEX_OP_SELECT_ARG1, ext.textureAlphaOperation);
        assertEquals(0, ext.alphaBlendEnabled);
        assertEquals(0, ext.alphaTestEnabled);
        assertEquals(TINT, ext.tFactor);
    }

    @Test
    void thePatternStackBlendsOverTheBaseThroughTextureAlphaWithItsTintsInTheVertices() {
        // 画布图案按绘制顺序烘焙成一个网格，每层以顶点颜色携带染料颜色，
        // 所以整组应沿用按哈希标识的画布部件原本使用的顶点颜色混合方式。
        InstanceInfoBlendEXT ext = RemixEntitySubmitter.BANNER_PATTERN_BLEND;

        assertEquals(RT_TEXTURE_ARG_TEXTURE, ext.textureColorArg1Source);
        assertEquals(RT_TEXTURE_ARG_VERTEX_COLOR, ext.textureColorArg2Source);
        assertEquals(RT_TEX_OP_MODULATE, ext.textureColorOperation);
        // 覆盖率只由精灵决定。染料的 alpha 不能使图案变得更透明。
        assertEquals(RT_TEXTURE_ARG_TEXTURE, ext.textureAlphaArg1Source);
        assertEquals(RT_TEX_OP_SELECT_ARG1, ext.textureAlphaOperation);
        assertEquals(1, ext.alphaBlendEnabled);
        assertEquals(VK_BLEND_FACTOR_SRC_ALPHA, ext.srcColorBlendFactor);
        assertEquals(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, ext.dstColorBlendFactor);
        assertEquals(1, ext.alphaTestEnabled);
        assertEquals(VK_COMPARE_OP_GREATER, ext.alphaTestCompareOp);
        assertEquals(1, ext.alphaTestReferenceValue);
    }

    @Test
    void aPatternCuboidTakesTheVertexColourBlendWhateverItsTint() {
        assertSame(RemixEntitySubmitter.BANNER_PATTERN_BLEND, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, TINT, PatternCanvasRole.PATTERN));
        assertSame(RemixEntitySubmitter.BANNER_PATTERN_BLEND, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, WHITE, PatternCanvasRole.PATTERN));
    }

    @Test
    void aPlainTintModulatesAlphaAsWellAsColour() {
        // 监守者淡出和湿狼的着色不仅影响颜色，还会使用 alpha。
        InstanceInfoBlendEXT ext = RemixEntitySubmitter.tintModulateBlend(TINT);

        assertEquals(RT_TEXTURE_ARG_TFACTOR, ext.textureColorArg2Source);
        assertEquals(RT_TEXTURE_ARG_TFACTOR, ext.textureAlphaArg2Source);
        assertEquals(RT_TEX_OP_MODULATE, ext.textureAlphaOperation);
        assertEquals(0, ext.alphaBlendEnabled);
        assertEquals(TINT, ext.tFactor);
    }

    @Test
    void aPlacedBeaconLensUsesItsInstanceTintInsteadOfTheGenericBlockAtlasBlend() {
        InstanceInfoBlendEXT lens = submitter.blendExtForPart(
                BLOCK_ATLAS,
                EntitySurfaceMode.CUTOUT,
                true,
                TINT,
                PatternCanvasRole.NONE,
                true);

        assertEquals(RT_TEXTURE_ARG_TFACTOR, lens.textureColorArg2Source);
        assertEquals(TINT, lens.tFactor);
        assertSame(
                BlockTextureManager.ATLAS_CUTOUT_BLEND,
                submitter.blendExtForPart(
                        BLOCK_ATLAS,
                        EntitySurfaceMode.CUTOUT,
                        true,
                        TINT,
                        PatternCanvasRole.NONE,
                        false));
    }

    @Test
    void theSameRoleAndTintReturnOneInstance() {
        // setBlendExt 按引用检查变化。若每帧创建新对象，即使旗帜没有变化，每帧也会为每个部件更新场景实例。
        InstanceInfoBlendEXT base = submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, TINT, PatternCanvasRole.BASE);
        assertSame(base, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, TINT, PatternCanvasRole.BASE));

        InstanceInfoBlendEXT plain = submitter.blendExtFor(
                CREEPER, EntitySurfaceMode.CUTOUT, true, TINT, PatternCanvasRole.NONE);
        assertSame(plain, submitter.blendExtFor(
                CREEPER, EntitySurfaceMode.CUTOUT, true, TINT, PatternCanvasRole.NONE));
    }

    @Test
    void differentRolesWithOneTintAreDifferentInstances() {
        InstanceInfoBlendEXT base = submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, TINT, PatternCanvasRole.BASE);
        InstanceInfoBlendEXT pattern = submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, TINT, PatternCanvasRole.PATTERN);
        InstanceInfoBlendEXT plain = submitter.blendExtFor(
                CREEPER, EntitySurfaceMode.CUTOUT, true, TINT, PatternCanvasRole.NONE);

        assertNotSame(base, pattern);
        assertNotSame(base, plain);
        assertNotSame(pattern, plain);
        assertEquals(0, base.alphaBlendEnabled);
        assertEquals(1, pattern.alphaBlendEnabled);
        assertEquals(RT_TEX_OP_MODULATE, plain.textureAlphaOperation);
    }

    @Test
    void aWhiteBaseStillTakesTheBaseBlend() {
        // 白色快捷路径只适用于完全没有染色的部件。白色旗帜底布仍是画布底层，必须保留自身的 alpha 规则。
        InstanceInfoBlendEXT ext = submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, true, WHITE, PatternCanvasRole.BASE);

        assertNotSame(RemixEntitySubmitter.VERTEX_COLOR_MODULATE, ext);
        assertEquals(RT_TEX_OP_SELECT_ARG1, ext.textureAlphaOperation);
        assertEquals(WHITE, ext.tFactor);
    }

    @Test
    void aHashedCanvasPartKeepsTheVertexColourBlend() {
        assertSame(RemixEntitySubmitter.BANNER_PATTERN_BLEND, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.TRANSLUCENT, false, TINT, PatternCanvasRole.BASE));
        assertSame(RemixEntitySubmitter.BANNER_PATTERN_BLEND, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.OPAQUE, false, WHITE, PatternCanvasRole.NONE));
    }

    @Test
    void frameCuboidsAndUntintedCuboidsModulateByVertexColour() {
        // 使用顶点颜色调制时，白色网格显示的就是纹理本身。旗杆、横杆和未染色的生物部件无需缓存混合扩展。
        assertSame(RemixEntitySubmitter.VERTEX_COLOR_MODULATE, submitter.blendExtFor(
                BANNER_ATLAS, EntitySurfaceMode.OPAQUE, true, WHITE, PatternCanvasRole.FRAME));
        assertSame(RemixEntitySubmitter.VERTEX_COLOR_MODULATE, submitter.blendExtFor(
                CREEPER, EntitySurfaceMode.CUTOUT, true, WHITE, PatternCanvasRole.NONE));
        assertSame(RemixEntitySubmitter.VERTEX_COLOR_MODULATE, submitter.blendExtFor(
                CREEPER, EntitySurfaceMode.CUTOUT, false, TINT, PatternCanvasRole.NONE));
    }

    @Test
    void heldClearGlassBlendsAsTerrainBlendsPlacedGlass() {
        // 视图模型只调整透射测量距离，混合参数仍与世界相同。
        assertSame(BlockTextureManager.ATLAS_TRANSLUCENT_BLEND, submitter.blendExtFor(
                BLOCK_ATLAS, EntitySurfaceMode.VIEW_MODEL_STAINED_GLASS,
                false, WHITE, PatternCanvasRole.NONE));
        // 冰和透明玻璃都不能走方块裁切路径。冰的混合方式由材质本身定义。
        assertSame(BlockTextureManager.ATLAS_TRANSLUCENT_BLEND, submitter.blendExtFor(
                BLOCK_ATLAS, EntitySurfaceMode.ICE,
                false, WHITE, PatternCanvasRole.NONE));
        assertSame(BlockTextureManager.ATLAS_TRANSLUCENT_BLEND, submitter.blendExtFor(
                BLOCK_ATLAS, EntitySurfaceMode.GLASS,
                false, WHITE, PatternCanvasRole.NONE));
        assertSame(BlockTextureManager.ATLAS_CUTOUT_BLEND, submitter.blendExtFor(
                BLOCK_ATLAS, EntitySurfaceMode.CUTOUT,
                false, WHITE, PatternCanvasRole.NONE));
    }
}
