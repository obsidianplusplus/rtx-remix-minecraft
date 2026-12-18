/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;



/**
 * 验证刚性网格键依赖的对象身份规则。每种情况都可能因键错误而从池中取出其他部件的几何体，
 * 或取出按其他部件材质烘焙的网格。
 */
class RigidMeshKeyTest {

    private static final EntityTextureKey TEX_A = EntityTextureKey.of("minecraft", "a");
    private static final EntityTextureKey TEX_B = EntityTextureKey.of("minecraft", "b");

    private static RemixEntitySubmitter.CuboidMeshKey key(
            EntityTextureKey tex, int shellLayer, ModelPart.Polygon[] sides) {
        return key(tex, shellLayer, sides, null);
    }

    private static RemixEntitySubmitter.CuboidMeshKey key(
            EntityTextureKey tex, int shellLayer, ModelPart.Polygon[] sides, TextureAtlasSprite sprite) {
        return new RemixEntitySubmitter.CuboidMeshKey(
                tex, EntitySurfaceMode.OPAQUE, shellLayer, sides, sprite);
    }

    @Test
    void twoDistinctCuboidsNeverShareAMeshEvenIfIdenticallyShaped() {
        // 按对象身份区分。两棵分别烘焙的模型树可能包含几何形状完全相同的长方体，不能将它们当作同一对象。
        assertNotEquals(key(TEX_A, 0, new ModelPart.Polygon[6]),
                        key(TEX_A, 0, new ModelPart.Polygon[6]));
    }

    @Test
    void textureSeparatesEntitiesSharingOneModel() {
        // 所有玩家共用一个 ArmorFeatureRenderer 模型。铁甲和钻石甲使用相同长方体，区别仅在纹理。
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        assertNotEquals(key(TEX_A, 0, sides), key(TEX_B, 0, sides));
    }

    @Test
    void shellLayerSeparatesTheShellOffsetBakedIntoTheVertices() {
        // createRigidMesh 按 shellLayer × SHELL_OFFSET 向外扩展顶点。
        // 不同外壳层共用网格会使染色皮甲的覆盖层与本体重合，也会让旗帜的所有图案与染色底布重合。
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        assertNotEquals(key(TEX_A, 0, sides), key(TEX_A, 1, sides));
    }

    @Test
    void theSameCuboidUnderTwoSpritesKeysTwoMeshes() {
        // 一张床的长方体可使用十六种颜色的精灵，网格中烘焙了精灵的 UV。
        // 重新拼接图集后，即使精灵占用的矩形相同，也要区分两个对象的身份。
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite red = SpriteFixtures.sprite(0, 0, 4, 16);
        TextureAtlasSprite blue = SpriteFixtures.sprite(0, 0, 4, 16);

        assertEquals(key(TEX_A, 0, sides, red), key(TEX_A, 0, sides, red));
        assertNotEquals(key(TEX_A, 0, sides, red), key(TEX_A, 0, sides, blue));
    }

    @Test
    void aSpritelessCuboidNeverMatchesASpritedOne() {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite sprite = SpriteFixtures.sprite(0, 0, 4, 16);

        assertNotEquals(key(TEX_A, 0, sides, null), key(TEX_A, 0, sides, sprite));
        assertNotEquals(key(TEX_A, 0, sides, sprite), key(TEX_A, 0, sides, null));
    }

    @Test
    void lookupProbeAgreesWithTheStoredRecordsOnHashAndEquality() {
        // 池中保存记录对象，查询用可变键。HashMap 调用 probe.equals(stored)，且要求 hashCode 相同。
        // 单独提供哈希辅助方法，就是为保证两种键始终遵守同一规则。
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite sprite = SpriteFixtures.sprite(0, 0, 4, 16);
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();

        probe.setLayer(TEX_A, EntitySurfaceMode.OPAQUE, 2);
        probe.setCuboid(sides, sprite);
        RemixEntitySubmitter.RigidMeshKey cuboid = probe.immutableCopy();
        assertEquals(cuboid.hashCode(), probe.hashCode());
        assertTrue(probe.equals(cuboid));

        probe.setCuboid(sides, SpriteFixtures.sprite(0, 0, 4, 16));
        assertFalse(probe.equals(cuboid), "another sprite object must miss");
        probe.setCuboid(sides, null);
        assertFalse(probe.equals(cuboid), "a spriteless probe must miss a sprited record");

        probe.setHashed(EntityTopology.QUADS, 24, 0x1234_5678_9abc_def0L);
        RemixEntitySubmitter.RigidMeshKey hashed = probe.immutableCopy();
        assertEquals(hashed.hashCode(), probe.hashCode());
        assertTrue(probe.equals(hashed));
        assertFalse(probe.equals(cuboid));
    }

    @Test
    void topologyForksTheHashedKey() {
        // 三角带与一组四边形的其他字段都可能相同，但同一批顶点按不同索引组成不同三角形，几何体仍有区别。
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();
        probe.setLayer(TEX_A, EntitySurfaceMode.OPAQUE, 0);

        probe.setHashed(EntityTopology.QUADS, 8, 0x1234L);
        RemixEntitySubmitter.RigidMeshKey quads = probe.immutableCopy();
        probe.setHashed(EntityTopology.TRIANGLE_STRIP, 8, 0x1234L);

        assertFalse(probe.equals(quads));
        assertNotEquals(quads, probe.immutableCopy());
    }

    @Test
    void surfaceModeForksBothKeyForms() {
        // 材质会烘焙进池化网格，atlasSurfaceMode 逐个判断物品部件。
        // 同一层的两个部件即使其他字段相同，也可能需要不同材质。
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();

        probe.setLayer(TEX_A, EntitySurfaceMode.CUTOUT, 0);
        probe.setCuboid(sides, null);
        RemixEntitySubmitter.RigidMeshKey cutoutCuboid = probe.immutableCopy();
        probe.setHashed(EntityTopology.QUADS, 8, 0x1234L);
        RemixEntitySubmitter.RigidMeshKey cutoutHashed = probe.immutableCopy();

        probe.setLayer(TEX_A, EntitySurfaceMode.TRANSLUCENT, 0);
        probe.setCuboid(sides, null);
        assertFalse(probe.equals(cutoutCuboid));
        assertNotEquals(cutoutCuboid, probe.immutableCopy());
        probe.setHashed(EntityTopology.QUADS, 8, 0x1234L);
        assertFalse(probe.equals(cutoutHashed));
        assertNotEquals(cutoutHashed, probe.immutableCopy());
    }

    // 画布键
    //
    // 画布的全部图案组成一个网格。按绘制顺序为旗面长方体逐层烘焙各自的精灵与染色。
    // 键必须按顺序包含每一层，否则使用同一长方体的两面旗帜会共用图案。

    private static final int RED = 0xFFB02E26;
    private static final int BLUE = 0xFF3C44AA;

    /** 捕获的画布由底面部件和后续每个图案各自的部件组成，它们共用同一个长方体。 */
    private static RemixCapturingConsumer canvas(ModelPart.Polygon[] sides, TextureAtlasSprite[] sprites, int[] tints) {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        consumer.replayCuboidPart(sides, 0xFFFFFFFF, 0, null);
        for (int i = 0; i < sprites.length; i++) {
            consumer.replayCuboidPart(sides, tints[i], 0, sprites[i]);
        }
        consumer.finishOpenVertex();
        return consumer;
    }

    @Test
    void canvasProbeAgreesWithTheStoredRecord() {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite stripe = SpriteFixtures.sprite(0, 0, 4, 16);
        TextureAtlasSprite border = SpriteFixtures.sprite(4, 0, 4, 16);
        RemixCapturingConsumer canvas = canvas(sides, new TextureAtlasSprite[] {stripe, border}, new int[] {RED, BLUE});
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();

        probe.setLayer(TEX_A, EntitySurfaceMode.TRANSLUCENT, 1);
        probe.setCanvas(sides, canvas, 1, 2);
        RemixEntitySubmitter.RigidMeshKey record = probe.immutableCopy();

        assertTrue(record instanceof RemixEntitySubmitter.CanvasMeshKey);
        assertEquals(record.hashCode(), probe.hashCode());
        assertTrue(probe.equals(record));
        assertEquals(record, probe.immutableCopy());
    }

    @Test
    void aCanvasIsKeyedByEveryLayersSpriteAndTintInOrder() {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite stripe = SpriteFixtures.sprite(0, 0, 4, 16);
        TextureAtlasSprite border = SpriteFixtures.sprite(4, 0, 4, 16);
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();
        probe.setLayer(TEX_A, EntitySurfaceMode.TRANSLUCENT, 1);
        probe.setCanvas(sides, canvas(sides, new TextureAtlasSprite[] {stripe, border}, new int[] {RED, BLUE}), 1, 2);
        RemixEntitySubmitter.RigidMeshKey redStripeBlueBorder = probe.immutableCopy();

        // 图案相同，染料不同。
        probe.setCanvas(sides, canvas(sides, new TextureAtlasSprite[] {stripe, border}, new int[] {BLUE, RED}), 1, 2);
        assertFalse(probe.equals(redStripeBlueBorder), "a recoloured layer must miss");
        // 染料相同，图案顺序互换，边框现在位于条纹下方。
        probe.setCanvas(sides, canvas(sides, new TextureAtlasSprite[] {border, stripe}, new int[] {RED, BLUE}), 1, 2);
        assertFalse(probe.equals(redStripeBlueBorder), "reordered layers must miss");
        // 少一层。
        probe.setCanvas(sides, canvas(sides, new TextureAtlasSprite[] {stripe}, new int[] {RED}), 1, 1);
        assertFalse(probe.equals(redStripeBlueBorder), "a shorter stack must miss");
        // 重新拼接图集后，相同矩形对应新的 Sprite 对象。
        probe.setCanvas(sides, canvas(sides,
                new TextureAtlasSprite[] {SpriteFixtures.sprite(0, 0, 4, 16), border}, new int[] {RED, BLUE}), 1, 2);
        assertFalse(probe.equals(redStripeBlueBorder), "another sprite object must miss");
        // 另一个长方体使用相同的图案设计。
        probe.setCanvas(new ModelPart.Polygon[6],
                canvas(sides, new TextureAtlasSprite[] {stripe, border}, new int[] {RED, BLUE}), 1, 2);
        assertFalse(probe.equals(redStripeBlueBorder), "another cuboid must miss");
    }

    @Test
    void aCanvasNeverMatchesACuboidOrHashedKeyOnTheSameLayer() {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        TextureAtlasSprite stripe = SpriteFixtures.sprite(0, 0, 4, 16);
        RemixEntitySubmitter.RigidMeshLookupKey probe =
                new RemixEntitySubmitter.RigidMeshLookupKey();
        probe.setLayer(TEX_A, EntitySurfaceMode.TRANSLUCENT, 1);

        probe.setCuboid(sides, stripe);
        RemixEntitySubmitter.RigidMeshKey cuboid = probe.immutableCopy();
        probe.setHashed(EntityTopology.QUADS, 24, 0x1234L);
        RemixEntitySubmitter.RigidMeshKey hashed = probe.immutableCopy();

        probe.setCanvas(sides, canvas(sides, new TextureAtlasSprite[] {stripe}, new int[] {RED}), 1, 1);
        assertFalse(probe.equals(cuboid));
        assertFalse(probe.equals(hashed));
        RemixEntitySubmitter.RigidMeshKey canvas = probe.immutableCopy();
        assertNotEquals(cuboid, canvas);
        assertNotEquals(hashed, canvas);
    }
}
