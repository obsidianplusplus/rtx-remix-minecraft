/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.CanvasReader;
import net.minecraft.client.model.geom.ModelPart;
import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.minecraft.entity.RemixBlockEntityPass.STATIC_WORLD_CANVASES;
import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.PatternCanvasRole.BASE;
import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.PatternCanvasRole.FRAME;
import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.PatternCanvasRole.NONE;
import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.PatternCanvasRole.PATTERN;
import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.shellLayerFor;
import static com.nvidia.rtxremix.minecraft.entity.EntitySurfaceMode.CUTOUT;
import static com.nvidia.rtxremix.minecraft.entity.EntitySurfaceMode.OPAQUE;
import static com.nvidia.rtxremix.minecraft.entity.EntitySurfaceMode.TRANSLUCENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;




/**
 * 验证如何从捕获部件中识别旗帜和盾牌画布。
 * 区分染色底面与图案，确定不同画布的边界、原版用作深度衬底的不透明层长方体、
 * 每项烘焙深度，以及各所属对象的类别策略所增加的属性。
 */
class RemixEntitySubmitterPatternCanvasTest {

    private static final EntityTextureKey BANNER_ATLAS =
            EntityTextureKey.of("minecraft", "textures/atlas/banner_patterns.png");
    private static final EntityTextureKey SHIELD_ATLAS =
            EntityTextureKey.of("minecraft", "textures/atlas/shield_patterns.png");
    private static final EntityTextureKey CREEPER =
            EntityTextureKey.of("minecraft", "textures/entity/creeper/creeper.png");
    private static final int WHITE = 0xFFFFFFFF;

    // 按实际捕获记录骨骼。每次绘制长方体都压入独立骨骼，同一画布的各次绘制使用同姿态的不同骨骼。
    // 骨骼 0 至 2 分别对应衬底、底色与图案，骨骼 3 对应另一只手的姿态。
    private static final int BACKING = 0, BASE_PASS = 1, PATTERN_PASS = 2, OTHER_HAND = 3;
    private static final float[] BONES = bones(pose(0.5f), pose(0.5f), pose(0.5f), pose(-0.5f));

    private final ModelPart.Polygon[] flag = new ModelPart.Polygon[6];
    private final ModelPart.Polygon[] pole = new ModelPart.Polygon[6];
    private final ModelPart.Polygon[] plate = new ModelPart.Polygon[6];

    @Test
    void aTextureOffThePatternAtlasesHasNoRole() {
        CanvasReader reader = reader();
        for (EntitySurfaceMode mode : EntitySurfaceMode.values()) {
            reader.beginLayer(CREEPER, mode);
            assertEquals(NONE, reader.next(flag, BASE_PASS), mode.name());
            assertEquals(NONE, reader.next(flag, PATTERN_PASS), mode.name());
        }
    }

    @Test
    void solidCanvasCuboidsAreTheFrameWhateverTheirPositionOrPose() {
        // 旗杆、横杆、握柄和未染色衬底均在不透明层绘制，都不计入画布深度。
        CanvasReader reader = reader();
        reader.beginLayer(BANNER_ATLAS, OPAQUE);
        assertEquals(FRAME, reader.next(pole, BACKING));
        assertEquals(FRAME, reader.next(flag, BACKING));
        assertEquals(FRAME, reader.next(flag, OTHER_HAND));

        reader.beginLayer(BANNER_ATLAS, CUTOUT);
        assertEquals(FRAME, reader.next(flag, BASE_PASS));
    }

    @Test
    void oneCanvasIsARunOfOneCuboidAtOnePoseWithTheBaseFirst() {
        CanvasReader reader = reader();
        reader.beginLayer(BANNER_ATLAS, TRANSLUCENT);

        assertEquals(BASE, reader.next(flag, BASE_PASS));
        assertEquals(0, reader.depth());
        assertEquals(PATTERN, reader.next(flag, PATTERN_PASS));
        assertEquals(1, reader.depth());
        // 相同图案绘制两次也属于不同深度的两张贴花。
        assertEquals(PATTERN, reader.next(flag, PATTERN_PASS));
        assertEquals(2, reader.depth());
    }

    @Test
    void theSameCuboidAtAnotherPoseStartsANewCanvas() {
        // 双手各持一面盾牌，或掉落旗帜堆中的多个副本，会通过同一个半透明层以多个姿态绘制同一个长方体。
        // 每个姿态对应独立画布，底面不透明，深度从零开始。
        CanvasReader reader = reader();
        reader.beginLayer(SHIELD_ATLAS, TRANSLUCENT);

        assertEquals(BASE, reader.next(plate, BASE_PASS));
        assertEquals(PATTERN, reader.next(plate, PATTERN_PASS));
        assertEquals(BASE, reader.next(plate, OTHER_HAND));
        assertEquals(0, reader.depth());
        assertEquals(PATTERN, reader.next(plate, OTHER_HAND));
        assertEquals(1, reader.depth());
    }

    @Test
    void anotherCuboidAtTheSamePoseStartsANewCanvas() {
        CanvasReader reader = reader();
        reader.beginLayer(BANNER_ATLAS, TRANSLUCENT);

        assertEquals(BASE, reader.next(flag, BASE_PASS));
        assertEquals(BASE, reader.next(plate, PATTERN_PASS));
        assertEquals(0, reader.depth());
    }

    @Test
    void beginningALayerClosesTheRun() {
        CanvasReader reader = reader();
        reader.beginLayer(BANNER_ATLAS, TRANSLUCENT);
        reader.next(flag, BASE_PASS);
        reader.next(flag, PATTERN_PASS);

        reader.beginLayer(BANNER_ATLAS, TRANSLUCENT);
        assertEquals(BASE, reader.next(flag, PATTERN_PASS));
        assertEquals(0, reader.depth());
    }

    @Test
    void canvasCuboidsAddTheirDepthToTheShellLayer() {
        // 底色与图案共用一个渲染层，只按图层序号会把它们全部烘焙到同一深度。
        assertEquals(1, shellLayerFor(1, 0, BASE));
        assertEquals(3, shellLayerFor(1, 2, PATTERN));
    }

    @Test
    void everyOtherPartKeepsItsLayerOrdinal() {
        assertEquals(1, shellLayerFor(1, 2, FRAME));
        assertEquals(1, shellLayerFor(1, 2, NONE));
    }

    @Test
    void blockEntityCanvasPolicyMarksOnlyPatternsAsStaticDecals() {
        // 放置后的旗帜图案是底面上的贴花。底面、旗杆和不在图案图集上的部分都保留普通几何体。
        assertEquals(InstanceCategoryBit.DECAL_STATIC, STATIC_WORLD_CANVASES.categoryFlags(PATTERN));
        assertEquals(0, STATIC_WORLD_CANVASES.categoryFlags(NONE));
        assertEquals(0, STATIC_WORLD_CANVASES.categoryFlags(FRAME));
        assertEquals(0, STATIC_WORLD_CANVASES.categoryFlags(BASE));
    }

    @Test
    void theBackingClothIsTheBaseCuboidDrawnAgainAtTheBasePoseOnTheSolidLayer() {
        CanvasReader reader = reader();
        reader.collectBases(BANNER_ATLAS, TRANSLUCENT,
                layer(new ModelPart.Polygon[][] {flag, flag}, BASE_PASS, PATTERN_PASS));
        reader.beginLayer(BANNER_ATLAS, OPAQUE);

        assertTrue(reader.isBacking(reader.next(flag, BACKING), flag, BACKING));
        assertFalse(reader.isBacking(reader.next(pole, BACKING), pole, BACKING));
        assertFalse(reader.isBacking(reader.next(flag, OTHER_HAND), flag, OTHER_HAND));
    }

    @Test
    void aPatternlessShieldBesideAPatternedOneKeepsItsPlate() {
        // 两面盾牌由同一个 ShieldEntityModel 渲染，面板共用一个长方体。
        // 只有姿态能区分素色盾牌面板和另一面盾牌的衬底。
        CanvasReader reader = reader();
        reader.collectBases(SHIELD_ATLAS, TRANSLUCENT,
                layer(new ModelPart.Polygon[][] {plate, plate}, BASE_PASS, PATTERN_PASS));
        reader.beginLayer(SHIELD_ATLAS, OPAQUE);

        assertFalse(reader.isBacking(reader.next(plate, OTHER_HAND), plate, OTHER_HAND));
        assertTrue(reader.isBacking(reader.next(plate, BACKING), plate, BACKING));
    }

    @Test
    void aPatternlessShieldAloneKeepsItsPlate() {
        // 无图案时面板只在不透明层绘制，它本身就是完整盾面，没有要承托的图案。
        CanvasReader reader = reader();
        reader.beginLayer(SHIELD_ATLAS, OPAQUE);
        assertFalse(reader.isBacking(reader.next(plate, BACKING), plate, BACKING));
    }

    @Test
    void onlySolidLayerCuboidsCanBeTheBacking() {
        // 半透明绘制本身就是画布，按哈希标识的部件没有可匹配的长方体，图案图集之外的纹理也没有相应画布。
        CanvasReader reader = reader();
        reader.collectBases(BANNER_ATLAS, TRANSLUCENT,
                layer(new ModelPart.Polygon[][] {flag}, BASE_PASS));

        assertFalse(reader.isBacking(BASE, flag, BASE_PASS));
        assertFalse(reader.isBacking(PATTERN, flag, PATTERN_PASS));
        assertFalse(reader.isBacking(FRAME, null, BACKING));
        assertFalse(reader.isBacking(NONE, flag, BACKING));
    }

    @Test
    void solidLayersHoldNoBases() {
        CanvasReader reader = reader();
        reader.collectBases(BANNER_ATLAS, OPAQUE,
                layer(new ModelPart.Polygon[][] {flag}, BACKING));
        reader.beginLayer(BANNER_ATLAS, OPAQUE);
        assertFalse(reader.isBacking(reader.next(flag, BACKING), flag, BACKING));
    }

    @Test
    void beginningAnEntityForgetsThePreviousEntitysBases() {
        CanvasReader reader = reader();
        reader.collectBases(BANNER_ATLAS, TRANSLUCENT,
                layer(new ModelPart.Polygon[][] {flag}, BASE_PASS));

        reader.beginEntity(BONES);
        reader.beginLayer(BANNER_ATLAS, OPAQUE);
        assertFalse(reader.isBacking(reader.next(flag, BACKING), flag, BACKING));
    }

    private static CanvasReader reader() {
        CanvasReader reader = new CanvasReader();
        reader.beginEntity(BONES);
        return reader;
    }

    /** 按给定顺序保存长方体的捕获图层，每个长方体各用一个骨骼。 */
    private static RemixCapturingConsumer layer(ModelPart.Polygon[][] sides, int... bones) {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        for (int i = 0; i < sides.length; i++) {
            consumer.replayCuboidPart(sides[i], WHITE, bones[i], null);
        }
        consumer.finishOpenVertex();
        return consumer;
    }

    /** 捕获布局中的单个骨骼由三行四列表示，这里只包含平移。 */
    private static float[] pose(float x) {
        return new float[] {
                1f, 0f, 0f, x,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f};
    }

    private static float[] bones(float[]... poses) {
        float[] data = new float[poses.length * 12];
        for (int i = 0; i < poses.length; i++) {
            System.arraycopy(poses[i], 0, data, i * 12, 12);
        }
        return data;
    }
}
