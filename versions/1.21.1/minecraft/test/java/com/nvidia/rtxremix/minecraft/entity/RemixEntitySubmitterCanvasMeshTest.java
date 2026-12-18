/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter.SHELL_OFFSET;
import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;



/**
 * 验证如何将画布图案栈烘焙为单个网格。Remix 按图元索引合成射线穿过的共面贴花，深度无法区分它们。
 * 同一旗帜的各层必须按绘制顺序放进同一个网格。拓扑相同的多个网格会并列，最终按遍历顺序合成，
 * 可能使下层图案盖住上层。
 */
class RemixEntitySubmitterCanvasMeshTest {

    private static final int LIGHT_BLUE = 0xFF3AB3DA;
    private static final int LIGHT_GRAY = 0xFF9D9D97;
    private static final int GREEN = 0xFF5E7C16;
    private static final int CYAN = 0xFF169C9C;
    private static final int VERTICES_PER_CUBOID = 24;
    /** 旗帜请求的第二个图层是无轮廓的半透明层。 */
    private static final int LAYER = 1;
    private static final int BASE_PART = 0;
    private static final int FIRST_PATTERN = 1;
    private static final int PATTERN_COUNT = 3;
    private static final float EPSILON = 1e-7f;

    private final ModelPart.Polygon[] flag = flag();
    private final TextureAtlasSprite baseSprite = SpriteFixtures.sprite(0, 0, 64, 512);
    private final TextureAtlasSprite rhombus = SpriteFixtures.sprite(64, 0, 64, 512);
    private final TextureAtlasSprite flower = SpriteFixtures.sprite(128, 0, 64, 512);
    private final TextureAtlasSprite halfBottom = SpriteFixtures.sprite(192, 0, 64, 512);
    private final TextureAtlasSprite[] patternSprites = {rhombus, flower, halfBottom};
    private final int[] patternTints = {LIGHT_GRAY, GREEN, CYAN};

    @Test
    void theStackIsOneRunOfCuboidsInPaintOrderEachWithItsOwnTint() {
        RemixCapturingConsumer scratch = emitBeachCanvas();

        assertEquals(PATTERN_COUNT * VERTICES_PER_CUBOID, scratch.getVertexCount());
        int[] colors = scratch.getColors();
        for (int layer = 0; layer < PATTERN_COUNT; layer++) {
            for (int v = 0; v < VERTICES_PER_CUBOID; v++) {
                assertEquals(patternTints[layer], colors[layer * VERTICES_PER_CUBOID + v],
                        "tint of layer " + layer + " vertex " + v);
            }
        }
    }

    @Test
    void eachLayerIsPaintedWithItsOwnSprite() {
        RemixCapturingConsumer scratch = emitBeachCanvas();

        float[] tu = scratch.getTu();
        float[] tv = scratch.getTv();
        int i = 0;
        for (int layer = 0; layer < PATTERN_COUNT; layer++) {
            TextureAtlasSprite sprite = patternSprites[layer];
            for (ModelPart.Polygon quad : flag) {
                for (ModelPart.Vertex vertex : quad.vertices) {
                    // 样本在 512 像素的图集中各占 64 像素，模型的纹理坐标已归一化。
                    assertEquals(sprite.getU0() + vertex.u * (64f / 512f), tu[i], EPSILON, "顶点 U " + i);
                    assertEquals(sprite.getV0() + vertex.v * (64f / 512f), tv[i], EPSILON, "顶点 V " + i);
                    i++;
                }
            }
        }
    }

    @Test
    void layersStepOutwardFromTheBaseInPaintOrder() {
        // 底层位于图层自身的外壳上，第 k 个图案再向外偏移 k + 1 层，与拆分部件时的深度相同。
        // 这样整组图案都在不透明底面之前，手持画布也能继续按深度排序。
        RemixCapturingConsumer scratch = emitBeachCanvas();

        float[] px = scratch.getPx(), py = scratch.getPy(), pz = scratch.getPz();
        int i = 0;
        for (int layer = 0; layer < PATTERN_COUNT; layer++) {
            float shell = (LAYER + layer + 1) * SHELL_OFFSET;
            for (ModelPart.Polygon quad : flag) {
                for (ModelPart.Vertex vertex : quad.vertices) {
                    assertEquals(vertex.pos.x / 16f + quad.normal.x() * shell, px[i], EPSILON, "x of vertex " + i);
                    assertEquals(vertex.pos.y / 16f + quad.normal.y() * shell, py[i], EPSILON, "y of vertex " + i);
                    assertEquals(vertex.pos.z / 16f + quad.normal.z() * shell, pz[i], EPSILON, "z of vertex " + i);
                    i++;
                }
            }
        }
    }

    /** 模拟缓存池未命中时烘焙海滩旗帜的前三个图案。 */
    private RemixCapturingConsumer emitBeachCanvas() {
        RemixCapturingConsumer source = new RemixCapturingConsumer(null, true);
        source.replayCuboidPart(flag, LIGHT_BLUE, 1, baseSprite);
        for (int layer = 0; layer < PATTERN_COUNT; layer++) {
            source.replayCuboidPart(flag, patternTints[layer], 1, patternSprites[layer]);
        }
        source.finishOpenVertex();
        assertEquals(BASE_PART + 1 + PATTERN_COUNT, source.getPartCount());

        RemixCapturingConsumer scratch = new RemixCapturingConsumer(null, false);
        RemixEntitySubmitter.emitCanvasPatterns(scratch, source, FIRST_PATTERN, PATTERN_COUNT, LAYER);
        scratch.finishOpenVertex();
        return scratch;
    }

    /** 旗面形状的长方体，六个面的法线不同，UV 对应旗帜中 20×40 的旗面矩形。 */
    private static ModelPart.Polygon[] flag() {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[6];
        Direction[] directions = Direction.values();
        for (int q = 0; q < sides.length; q++) {
            ModelPart.Vertex[] vertices = new ModelPart.Vertex[4];
            for (int v = 0; v < 4; v++) {
                vertices[v] = new ModelPart.Vertex(new Vector3f(q + v, q * 2, v), 0f, 0f);
            }
            sides[q] = new ModelPart.Polygon(vertices, 1, 1, 21, 41, 64, 64, false, directions[q]);
        }
        return sides;
    }
}
