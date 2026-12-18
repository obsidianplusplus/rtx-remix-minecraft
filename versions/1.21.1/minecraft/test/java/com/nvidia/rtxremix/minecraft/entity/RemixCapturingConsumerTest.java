/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;




class RemixCapturingConsumerTest {

    @AfterEach
    void clearRenderContext() {
        EntityRenderContext.get().reset();
    }

    @Test
    void matrixVertexRetainsLocalPositionAndCapturesPoseDuringRemixPass() {
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);

        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        Matrix4f pose = new Matrix4f()
                .translate(3.0f, 4.0f, 5.0f)
                .rotateY(0.25f);

        consumer.addVertex(pose, -64.0f, 64.0f, -0.01f);
        consumer.finishOpenVertex();

        assertEquals(1, consumer.getVertexCount());
        assertEquals(-64.0f, consumer.getPx()[0]);
        assertEquals(64.0f, consumer.getPy()[0]);
        assertEquals(-0.01f, consumer.getPz()[0]);
        assertEquals(0, consumer.getBoneIndices()[0]);
        assertEquals(1, context.getBoneCount());
        assertEquals(pose, context.getBoneTransforms().getFirst());
    }

    @Test
    void projectedTexcoordsFollowEachQuadsPlaneAndContinueAcrossBlocks() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        consumer.projectTexcoords(8, 4, -1, 64, 9);
        Matrix4f pose = new Matrix4f();

        // 按原版提交顺序，先传末地传送门顶面，再传末地折跃门北面，均只传位置。
        float top = 0.75f;
        float[][] quads = {
                {0, top, 1}, {1, top, 1}, {1, top, 0}, {0, top, 0},
                {1, 1, 0}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}
        };
        for (float[] p : quads) {
            consumer.addVertex(pose, p[0], p[1], p[2]);
        }
        consumer.finishOpenVertex();

        // 顶面 U 从 X = -1 向东增加，起点位于 8 格纹理块的第 7 格。V 从 Z = 9 向北，
        // 对应 -10 到 -9，即模 8 后的 6 到 7。北面 U 向西，-X 从 1 到 0，
        // V 沿 Y 轴向上，Y = 64 对应 4 格侧面高度的起点 0。
        float[] tu = consumer.getTu();
        float[] tv = consumer.getTv();
        assertEquals(7.0f / 8, tu[0]);
        assertEquals(6.0f / 8, tv[0]);
        assertEquals(1.0f, tu[1]);
        assertEquals(7.0f / 8, tv[2]);
        assertEquals(0.0f, tu[4]);
        assertEquals(1.0f / 4, tv[4]);
        assertEquals(0.0f, tv[5]);
        assertEquals(1.0f / 8, tu[6]);
    }

    @Test
    void cubeSidesKeepOneHandednessRoundTheirEdges() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        consumer.projectTexcoords(8, 8, 0, 0, 0);
        Matrix4f pose = new Matrix4f();

        // 末地折跃门的四个侧面按南、东、北、西排列，从上方看为逆时针。
        // 每个面都从外部观察时向右延伸的那条边开始。
        float[][] quads = {
                {0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1},
                {1, 0, 1}, {1, 0, 0}, {1, 1, 0}, {1, 1, 1},
                {1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 1, 0},
                {0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}
        };
        for (float[] p : quads) {
            consumer.addVertex(pose, p[0], p[1], p[2]);
        }
        consumer.finishOpenVertex();

        // 沿逆时针移动等于从外部看向每个面的右侧移动。因此 U 在每个面上都递增，
        // 不能在边缘折返，否则图案会沿边缘镜像。
        float[] tu = consumer.getTu();
        for (int face = 0; face < 4; face++) {
            int first = face * 4;
            assertTrue(tu[first + 1] > tu[first], "face " + face);
        }
    }

    @Test
    void projectedCoordinateOfOneBlocksFarEdgeIsTheNextBlocksNearEdge() {
        for (int origin = -9; origin < 9; origin++) {
            if (Math.floorMod(origin, 8) != 7) {
                assertEquals(RemixCapturingConsumer.projectedCoordinate(origin, 1.0f, 8, true),
                        RemixCapturingConsumer.projectedCoordinate(origin + 1, 0.0f, 8, true), 1e-6f);
            }
            // 沿坐标轴反向时也一样，递减坐标发生回绕的地方除外。
            if (Math.floorMod(-origin - 2, 8) != 7) {
                assertEquals(RemixCapturingConsumer.projectedCoordinate(origin, 1.0f, 8, false),
                        RemixCapturingConsumer.projectedCoordinate(origin + 1, 0.0f, 8, false), 1e-6f);
            }
        }
    }

    @Test
    void reinitStopsProjectingTexcoords() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        consumer.projectTexcoords(8, 8, 3, 0, 3);
        consumer.clear();
        consumer.reinit(null, true, EntityTopology.QUADS, false);
        Matrix4f pose = new Matrix4f();
        for (int i = 0; i < 4; i++) {
            consumer.addVertex(pose, i & 1, 0, i >> 1).setUv(0.25f, 0.5f);
        }
        consumer.finishOpenVertex();

        assertEquals(0.25f, consumer.getTu()[3]);
        assertEquals(0.5f, consumer.getTv()[3]);
    }

    private static int[] quadVertexData(float[][] positions) {
        int[] vd = new int[32];
        for (int v = 0; v < 4; v++) {
            vd[v * 8] = Float.floatToRawIntBits(positions[v][0]);
            vd[v * 8 + 1] = Float.floatToRawIntBits(positions[v][1]);
            vd[v * 8 + 2] = Float.floatToRawIntBits(positions[v][2]);
        }
        return vd;
    }

    @Test
    void onlyAFullLayerFaceOfAnItemCardIsACardFace() {
        float front = 7.5f / 16, back = 8.5f / 16;
        int[] frontFace = quadVertexData(new float[][] {{0, 0, front}, {1, 0, front}, {1, 1, front}, {0, 1, front}});
        int[] backFace = quadVertexData(new float[][] {{0, 0, back}, {0, 1, back}, {1, 1, back}, {1, 0, back}});
        assertTrue(RemixCapturingConsumer.isFullCardFace(frontFace, Direction.NORTH));
        assertTrue(RemixCapturingConsumer.isFullCardFace(backFace, Direction.SOUTH));
        // 侧面的窄条沿平片厚度跨过一列纹素，朝向与平片所在平面平行。
        int[] sliver = quadVertexData(new float[][] {
                {0.4375f, 0.625f, front}, {0.5625f, 0.625f, front}, {0.5625f, 0.625f, back}, {0.4375f, 0.625f, back}});
        assertFalse(RemixCapturingConsumer.isFullCardFace(sliver, Direction.UP));
        assertFalse(RemixCapturingConsumer.isFullCardFace(sliver, Direction.NORTH));
        // 方块模型的完整面位于方块自身的平面上，与物品平片的平面不同。
        int[] blockFace = quadVertexData(new float[][] {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}});
        assertFalse(RemixCapturingConsumer.isFullCardFace(blockFace, Direction.SOUTH));
        // 生成的面若未覆盖整张平片，也不能视为完整的图层面。
        int[] partial = quadVertexData(new float[][] {{0, 0, front}, {0.5f, 0, front}, {0.5f, 1, front}, {0, 1, front}});
        assertFalse(RemixCapturingConsumer.isFullCardFace(partial, Direction.NORTH));
    }

    private static boolean[] mask(String[] rows) {
        int w = rows[0].length();
        boolean[] opaque = new boolean[w * rows.length];
        for (int y = 0; y < rows.length; y++) {
            for (int x = 0; x < w; x++) opaque[y * w + x] = rows[y].charAt(x) == '#';
        }
        return opaque;
    }

    @Test
    void opaqueRectsMergeRowsWithTheSameRunsAndStopAtTheCap() {
        // 火把头宽四个纹素，占两行，下方的杆宽两个纹素，头部上方为空。
        int[] torch = RemixCapturingConsumer.opaqueRects(
                mask(new String[] {"......", ".####.", ".####.", "..##..", "..##..", "..##.."}), 6, 6, 16);
        assertArrayEquals(new int[] {1, 1, 5, 3, 2, 3, 4, 6}, torch);
        // 同行的两段连续纹素可与下一行相同的两段合并，两行不同则不能合并。
        int[] split = RemixCapturingConsumer.opaqueRects(
                mask(new String[] {"##.##", "##.##", "##..#"}), 5, 3, 16);
        assertArrayEquals(new int[] {0, 0, 2, 2, 3, 0, 5, 2, 0, 2, 2, 3, 4, 2, 5, 3}, split);
        // 棋盘格图案每个纹素都需要一个矩形，超过上限时保留原版四边形。
        assertNull(RemixCapturingConsumer.opaqueRects(
                mask(new String[] {"#.#.", ".#.#", "#.#.", ".#.#"}), 4, 4, 7));
    }

    @Test
    void cardTexelEdgesUseTheItemModelGeneratorsArithmetic() {
        // 窄条烘焙时先算 texel × (16 / size)，再除以 16。重建的面必须得到完全相同的浮点值，才能共享顶点。
        for (int size : new int[] {16, 64, 48}) {
            float scale = 16.0f / size;
            for (int edge = 0; edge <= size; edge++) {
                assertEquals((edge * scale) / 16.0f, RemixCapturingConsumer.cardX(edge, size), "x edge " + edge + " of " + size);
                assertEquals((16.0f - edge * scale) / 16.0f, RemixCapturingConsumer.cardY(edge, size), "y edge " + edge + " of " + size);
            }
        }
        assertEquals(1f, RemixCapturingConsumer.cardY(0, 64), "row 0 is the top of the card");
        assertEquals(0f, RemixCapturingConsumer.cardY(64, 64));
    }

    /** 位于 {@code z} 平面上的完整物品平片面。u 随 x 增加，镜像时方向相反。 */
    private static BakedQuad cardFace(TextureAtlasSprite sprite, float z, Direction face, boolean mirroredU) {
        int[] vd = new int[32];
        float[][] corners = {{0, 1}, {0, 0}, {1, 0}, {1, 1}};
        for (int v = 0; v < 4; v++) {
            float x = corners[v][0], y = corners[v][1];
            float span = sprite.getU1() - sprite.getU0();
            vd[v * 8] = Float.floatToRawIntBits(x);
            vd[v * 8 + 1] = Float.floatToRawIntBits(y);
            vd[v * 8 + 2] = Float.floatToRawIntBits(z);
            vd[v * 8 + 3] = 0xFFFFFFFF;
            vd[v * 8 + 4] = Float.floatToRawIntBits(mirroredU ? sprite.getU1() - span * x : sprite.getU0() + span * x);
            vd[v * 8 + 5] = Float.floatToRawIntBits(sprite.getV0() + (sprite.getV1() - sprite.getV0()) * (1 - y));
            vd[v * 8 + 7] = face == Direction.NORTH ? 0x00810000 : 0x007F0000;
        }
        return new BakedQuad(vd, -1, face, sprite, true);
    }

    private static void assertRect(float[] px, float[] py, int start, float x0, float x1, float y0, float y1) {
        boolean sawX0 = false, sawX1 = false, sawY0 = false, sawY1 = false;
        for (int i = start; i < start + 4; i++) {
            assertTrue(px[i] == x0 || px[i] == x1, "x of vertex " + i + " = " + px[i]);
            assertTrue(py[i] == y0 || py[i] == y1, "y of vertex " + i + " = " + py[i]);
            sawX0 |= px[i] == x0; sawX1 |= px[i] == x1; sawY0 |= py[i] == y0; sawY1 |= py[i] == y1;
        }
        assertTrue(sawX0 && sawX1 && sawY0 && sawY1, "rectangle at " + start + " spans both edges");
    }

    /** 方块图集中的 8×8 精灵。{@code '#'} 对应的纹素不透明，其他纹素的 alpha 为 0。 */
    private static SpriteContents spriteContents(String id, String[] rows) {
        NativeImage image = new NativeImage(8, 8, false);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) image.setPixelRGBA(x, y, rows[y].charAt(x) == '#' ? 0xFF808080 : 0);
        }
        return SpriteFixtures.contents(ResourceIds.fromNamespaceAndPath("minecraft", id), image);
    }

    private static TextureAtlasSprite atlasSprite(SpriteContents contents) {
        return new TextureAtlasSprite(ResourceIds.fromNamespaceAndPath("minecraft", "textures/atlas/blocks.png"), contents, 64, 64, 16, 32) {};
    }

    /** 按 ItemRenderer 绘制平面物品的方式渲染平片正反两个完整的面。 */
    private static void cardFaces(RemixCapturingConsumer consumer, TextureAtlasSprite sprite) {
        PoseStack.Pose pose = new PoseStack().last();
        float[] ones = {1, 1, 1, 1};
        consumer.putBulkData(pose, cardFace(sprite, 7.5f / 16, Direction.NORTH, false), ones, 1, 1, 1, 1, new int[4], OverlayTexture.NO_OVERLAY, false);
        consumer.putBulkData(pose, cardFace(sprite, 8.5f / 16, Direction.SOUTH, true), ones, 1, 1, 1, 1, new int[4], OverlayTexture.NO_OVERLAY, false);
        consumer.finishOpenVertex();
    }

    @Test
    void aFullCardFaceIsRebuiltAsItsOpaqueTexelRectangles() {
        EntityRenderContext.get().begin(true);
        SpriteContents contents = spriteContents("item/torch",
                new String[] {"........", "..####..", "..####..", "...##...", "...##...", "...##...", "...##...", "...##..."});
        TextureAtlasSprite sprite = atlasSprite(contents);
        try {
            RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
            cardFaces(consumer, sprite);

            // 火把头占第 1 到 2 行，杆占第 3 到 7 行，每面共两个矩形。
            // 空行和边缘不生成几何体，光线无需穿过这些区域的透明面。
            assertEquals(16, consumer.getVertexCount());
            assertEquals(1, consumer.getPartCount());
            assertEquals(RemixCapturingConsumer.NO_VERTICES, consumer.cardFaceOfPartStartingAt(0),
                    "a rebuilt card has no full face left to flag");
            float[] px = consumer.getPx(), py = consumer.getPy(), pz = consumer.getPz();
            float[] tu = consumer.getTu(), tv = consumer.getTv();
            for (int i = 0; i < 8; i++) assertEquals(7.5f / 16, pz[i], "front vertex " + i);
            for (int i = 8; i < 16; i++) assertEquals(8.5f / 16, pz[i], "back vertex " + i);
            for (int face = 0; face < 16; face += 8) {
                assertRect(px, py, face, 0.25f, 0.75f, 0.625f, 0.875f);
                assertRect(px, py, face + 4, 0.375f, 0.625f, 0f, 0.625f);
            }
            float span = sprite.getU1() - sprite.getU0();
            for (int i = 0; i < 16; i++) {
                float u = i < 8 ? sprite.getU0() + span * px[i] : sprite.getU1() - span * px[i];
                assertEquals(u, tu[i], 1e-6, "u of vertex " + i);
                assertEquals(sprite.getV0() + (sprite.getV1() - sprite.getV0()) * (1 - py[i]), tv[i], 1e-6, "v of vertex " + i);
            }
        } finally {
            contents.close();
        }
    }

    @Test
    void aClearGlassCardKeepsItsWholeFaces() {
        // 玻璃板物品是在平片上绘制玻璃纹理，边框纹素之间的 alpha 为 0。
        // 这些纹素与放置后的玻璃板一样，是材质产生折射的玻璃区域。只按不透明纹素重建会仅剩边框。
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);
        context.setBlockItemLayer(BlockTextureManager.L_GLASS);
        SpriteContents contents = spriteContents("block/glass",
                new String[] {"########", "#......#", "#.#....#", "#..#...#", "#...#..#", "#......#", "#......#", "########"});
        try {
            RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
            cardFaces(consumer, atlasSprite(contents));

            assertEquals(8, consumer.getVertexCount(), "one whole quad per face");
            assertEquals(1, consumer.getPartCount());
            assertEquals(0, consumer.cardFaceOfPartStartingAt(0),
                    "a whole card face is flagged so the shell offset keeps it in its plane");
            assertEquals(BlockTextureManager.L_GLASS, consumer.getPartBlockItemLayer(0));
            float[] px = consumer.getPx(), py = consumer.getPy();
            assertRect(px, py, 0, 0f, 1f, 0f, 1f);
            assertRect(px, py, 4, 0f, 1f, 0f, 1f);
        } finally {
            contents.close();
        }
    }

    /** 生成由四个位置不同、共用 {@code bone} 的顶点组成的四边形。 */
    private static void emitQuad(RemixCapturingConsumer consumer, int bone, float offset) {
        for (int v = 0; v < 4; v++) {
            consumer.acceptModelSpaceVertex(
                    offset + v, offset, offset, 0xFFFFFFFF, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, bone);
        }
    }

    @Test
    void consecutiveQuadsSharingAPivotBecomeOneRigidPart() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        emitQuad(consumer, 0, 2.0f);
        consumer.finishOpenVertex();

        assertEquals(1, consumer.getPartCount());
        assertEquals(0, consumer.getPartStart(0));
        assertEquals(8, consumer.getPartVertexCount(0));
        assertEquals(0, consumer.getPartBone(0));
    }

    @Test
    void aPivotChangeStartsANewRigidPart() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        emitQuad(consumer, 1, 2.0f);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(0, consumer.getPartStart(0));
        assertEquals(4, consumer.getPartVertexCount(0));
        assertEquals(0, consumer.getPartBone(0));
        assertEquals(4, consumer.getPartStart(1));
        assertEquals(4, consumer.getPartVertexCount(1));
        assertEquals(1, consumer.getPartBone(1));
    }

    @Test
    void identicalGeometryUnderDifferentPivotsHashesTheSame() {
        // 缓存池按几何形状索引，与枢轴无关。两个肢体上的相同长方体必须共用网格，仅实例变换不同。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        emitQuad(consumer, 1, 1.0f);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(consumer.getPartHash(0), consumer.getPartHash(1));
    }

    @Test
    void differingGeometryHashesDifferently() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        emitQuad(consumer, 1, 9.0f);
        consumer.finishOpenVertex();

        assertNotEquals(consumer.getPartHash(0), consumer.getPartHash(1));
    }

    @Test
    void aQuadWhoseVerticesDisagreeOnAPivotIsDroppedAndEndsTheRun() {
        // 顶点属于不同枢轴的四边形无法归入单个刚性部件，因此无法用同一个变换绘制。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        consumer.acceptModelSpaceVertex(0, 0, 0, 0xFFFFFFFF, 0, 0, 0, 1, 0, 0);
        consumer.acceptModelSpaceVertex(1, 0, 0, 0xFFFFFFFF, 0, 0, 0, 1, 0, 1);
        consumer.acceptModelSpaceVertex(2, 0, 0, 0xFFFFFFFF, 0, 0, 0, 1, 0, 0);
        consumer.acceptModelSpaceVertex(3, 0, 0, 0xFFFFFFFF, 0, 0, 0, 1, 0, 0);
        emitQuad(consumer, 0, 5.0f);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(4, consumer.getPartVertexCount(0));
        assertEquals(8, consumer.getPartStart(1), "the mixed quad's vertices must not be in any part");
        assertEquals(4, consumer.getPartVertexCount(1));
    }

    @Test
    void aScratchConsumerRecordsNoParts() {
        // 提交器重建时使用的临时缓冲只把长方体展开为顶点，无需回读其他内容，因此省去部件记录的开销。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, false);

        emitQuad(consumer, 0, 1.0f);
        consumer.finishOpenVertex();

        assertEquals(4, consumer.getVertexCount());
        assertEquals(0, consumer.getPartCount());
    }

    @Test
    void clearResetsPartRecords() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        emitQuad(consumer, 0, 1.0f);
        consumer.finishOpenVertex();
        assertEquals(1, consumer.getPartCount());

        consumer.clear();
        assertEquals(0, consumer.getPartCount());
    }

    /** 构造含 {@code quads} 个面的长方体四边形数组，每面四个顶点。 */
    private static ModelPart.Polygon[] quads(int count) {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[count];
        for (int q = 0; q < count; q++) {
            ModelPart.Vertex[] vs = new ModelPart.Vertex[4];
            for (int v = 0; v < 4; v++) {
                vs[v] = new ModelPart.Vertex(new Vector3f(q + v, q, 0.0f), v * 0.25f, q * 0.25f);
            }
            sides[q] = new ModelPart.Polygon(vs, 0, 0, 0, 0, 1, 1, false, Direction.NORTH);
        }
        return sides;
    }

    @Test
    void aCuboidRecordsAPartWithoutEmittingAnyVertices() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        consumer.acceptCuboid(quads(6), 0xFFFFFFFF, new Matrix4f(), null);
        consumer.finishOpenVertex();

        assertEquals(0, consumer.getVertexCount(), "cuboid geometry stays in the ModelPart");
        assertEquals(1, consumer.getPartCount());
        assertEquals(24, consumer.getPartVertexCount(0), "6 quads x 4 vertices");
        assertEquals(RemixCapturingConsumer.NO_VERTICES, consumer.getPartStart(0));
        assertEquals(0xFFFFFFFF, consumer.getPartTint(0));
        assertNotNull(consumer.getPartSides(0), "the part must carry its cuboid for the key");
    }

    @Test
    void rebuildingACuboidEmitsExactlyTheVerticesThePartPromised() {
        // 缓存池未命中时，提交器的临时消费者走这条路径。生成的数量必须与部件记录一致，
        // 否则 buildSurface 会越过几何数据末尾读取。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer recorder = new RemixCapturingConsumer(null, true);
        ModelPart.Polygon[] sides = quads(6);
        recorder.acceptCuboid(sides, 0xFFFFFFFF, new Matrix4f(), null);
        recorder.finishOpenVertex();

        RemixCapturingConsumer scratch = new RemixCapturingConsumer(null, false);
        scratch.emitCuboidGeometry(sides, 0xFFFFFFFF, 0, null);
        scratch.finishOpenVertex();

        assertEquals(recorder.getPartVertexCount(0), scratch.getVertexCount());
    }

    @Test
    void aCuboidAndAFollowingBakedQuadStayInSeparateParts() {
        // 长方体部件本身没有顶点，不能在后面拼接带顶点的几何体。混用会使 partStart 失去意义。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        consumer.acceptCuboid(quads(1), 0xFFFFFFFF, new Matrix4f(), null);
        emitQuad(consumer, 0, 3.0f);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(RemixCapturingConsumer.NO_VERTICES, consumer.getPartStart(0));
        assertEquals(0, consumer.getPartStart(1));
        assertNull(consumer.getPartSides(1), "captured geometry must not claim a cuboid");
    }

    // 使用精灵包装的长方体

    /**
     * 带实际 UV 矩形的长方体四边形。16×16 纹理中像素 (4, 4) 到 (12, 12) 的范围，
     * 经 Quad 构造器转换为 0.25 和 0.75 两个顶点 UV 边界值。
     */
    private static ModelPart.Polygon[] texturedQuads(int count) {
        ModelPart.Polygon[] sides = new ModelPart.Polygon[count];
        for (int q = 0; q < count; q++) {
            ModelPart.Vertex[] vs = new ModelPart.Vertex[4];
            for (int v = 0; v < 4; v++) {
                vs[v] = new ModelPart.Vertex(new Vector3f(q + v, q, v), 0.0f, 0.0f);
            }
            sides[q] = new ModelPart.Polygon(vs, 4, 4, 12, 12, 16, 16, false, Direction.NORTH);
        }
        return sides;
    }

    @Test
    void aCuboidRecordsItsSpriteAndClearDropsIt() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        TextureAtlasSprite sprite = SpriteFixtures.sprite(4, 8, 4, 16);

        consumer.acceptCuboid(quads(6), 0xFFFFFFFF, new Matrix4f(), sprite);
        consumer.replayCuboidPart(quads(6), 0xFFFFFFFF, 0, null);
        consumer.finishOpenVertex();

        assertSame(sprite, consumer.getPartSprite(0));
        assertNull(consumer.getPartSprite(1), "a cuboid drawn without the wrapper has no sprite");

        consumer.clear();
        assertNull(consumer.getPartSprite(0), "a pooled consumer must not keep the last entity's sprite alive");
    }

    @Test
    void rebuildingASpritedCuboidRemapsUvsThroughTheSpriteRectangle() {
        // SpriteTexturedVertexConsumer 转发顶点时逐个应用这一映射。Mixin 对截获的长方体跳过此步骤，
        // 因此重建时必须复现映射，否则池化网格会在图集中采样错误的位置。
        TextureAtlasSprite sprite = SpriteFixtures.sprite(4, 8, 4, 16);
        ModelPart.Polygon[] sides = texturedQuads(6);

        RemixCapturingConsumer scratch = new RemixCapturingConsumer(null, false);
        scratch.emitCuboidGeometry(sides, 0xFFFFFFFF, 0, sprite);
        scratch.finishOpenVertex();

        assertEquals(24, scratch.getVertexCount());
        int i = 0;
        for (ModelPart.Polygon quad : sides) {
            float minU = Float.POSITIVE_INFINITY, minV = Float.POSITIVE_INFINITY;
            float maxU = Float.NEGATIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
            for (ModelPart.Vertex vertex : quad.vertices) {
                float u = sprite.getU0() + (sprite.getU1() - sprite.getU0()) * vertex.u;
                float v = sprite.getV0() + (sprite.getV1() - sprite.getV0()) * vertex.v;
                assertEquals(u, scratch.getTu()[i], "u of vertex " + i);
                assertEquals(v, scratch.getTv()[i], "v of vertex " + i);
                minU = Math.min(minU, u); maxU = Math.max(maxU, u);
                minV = Math.min(minV, v); maxV = Math.max(maxV, v);
                i++;
            }
            // POM 的循环矩形由重新映射的 UV 推导，应位于精灵内部，不能跨越整张图集。
            assertTrue(minU < maxU && minV < maxV, "the quad must have a UV rectangle");
            assertTrue(minU >= sprite.getU0() && maxU <= sprite.getU1());
            assertTrue(minV >= sprite.getV0() && maxV <= sprite.getV1());
            int expectedMin = HardcodedVertex.packHalf2x16(minU, minV);
            int expectedMax = HardcodedVertex.packHalf2x16(maxU, maxV);
            for (int k = i - 4; k < i; k++) {
                assertEquals(expectedMin, scratch.getTexcoordBoundsMin()[k], "bounds min of vertex " + k);
                assertEquals(expectedMax, scratch.getTexcoordBoundsMax()[k], "bounds max of vertex " + k);
            }
        }
    }

    @Test
    void rebuildingASpritelessCuboidKeepsModelUvs() {
        // 头颅与生物模型绘制时未经过包装，UV 已经指向整张纹理，必须原样传递。
        ModelPart.Polygon[] sides = texturedQuads(1);

        RemixCapturingConsumer scratch = new RemixCapturingConsumer(null, false);
        scratch.emitCuboidGeometry(sides, 0xFFFFFFFF, 0, null);
        scratch.finishOpenVertex();

        for (int v = 0; v < 4; v++) {
            assertEquals(sides[0].vertices[v].u, scratch.getTu()[v], "u of vertex " + v);
            assertEquals(sides[0].vertices[v].v, scratch.getTv()[v], "v of vertex " + v);
        }
    }

    // 顶点颜色通道顺序
    //
    // Remix 从小端缓冲区按 VK_FORMAT_B8G8R8A8_UNORM 读取 HardcodedVertex.color，
    // 因此捕获的整数必须是 ARGB（0xAARRGGBB）。

    @Test
    void channelColorPacksArgb() {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        consumer.addVertex(0.0f, 0.0f, 0.0f);
        consumer.setColor(0x11, 0x22, 0x33, 0xFF);
        consumer.setNormal(0.0f, 0.0f, 1.0f);

        assertEquals(0xFF112233, consumer.getColors()[0]);
    }

    @Test
    void channelColorAgreesWithPackedArgbOverload() {
        RemixCapturingConsumer channels = new RemixCapturingConsumer(null, true);
        channels.addVertex(0.0f, 0.0f, 0.0f);
        channels.setColor(0x11, 0x22, 0x33, 0xFF);
        channels.setNormal(0.0f, 0.0f, 1.0f);

        RemixCapturingConsumer packed = new RemixCapturingConsumer(null, true);
        packed.addVertex(0.0f, 0.0f, 0.0f);
        packed.setColor(0xFF112233);
        packed.setNormal(0.0f, 0.0f, 1.0f);

        assertEquals(packed.getColors()[0], channels.getColors()[0]);
    }

    /**
     * 构造一个四边形所需的 BakedQuad 顶点数据。Minecraft 将颜色元素打包为 0xAABBGGRR，红色在最低字节。
     */
    private static BakedQuad bakedQuad(int packedAbgr) {
        int[] vertexData = new int[4 * 8];
        for (int v = 0; v < 4; v++) {
            vertexData[v * 8 + 3] = packedAbgr;
            vertexData[v * 8 + 7] = 0x007F0000; // 朝向 +Z 的面法线
        }
        return new BakedQuad(vertexData, -1, Direction.UP, null, true);
    }

    @Test
    void bakedQuadTintWithoutColorizePacksArgb() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        consumer.putBulkData(new PoseStack().last(), bakedQuad(0xFFFFFFFF),
                new float[]{1.0f, 1.0f, 1.0f, 1.0f},
                1.0f, 0.0f, 0.0f, 1.0f,
                new int[]{0, 0, 0, 0}, OverlayTexture.NO_OVERLAY, false);

        // 纯红色染色传入后仍应是纯红色，不能颠倒红蓝通道。
        assertEquals(0xFFFF0000, consumer.getColors()[0]);
    }

    @Test
    void bakedQuadColorizeMultipliesMatchingChannels() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        // 顶点基色为 r=0x80、g=0x40、b=0x20，染色时蓝色使用一半强度。
        consumer.putBulkData(new PoseStack().last(), bakedQuad(0xFF204080),
                new float[]{1.0f, 1.0f, 1.0f, 1.0f},
                1.0f, 1.0f, 0.5f, 1.0f,
                new int[]{0, 0, 0, 0}, OverlayTexture.NO_OVERLAY, true);

        assertEquals(0xFF804010, consumer.getColors()[0]);
    }

    // 方块物品图层

    /** 在 {@code pose} 下绘制一个烘焙四边形，模拟 ItemRenderer 绘制物品模型的方式。 */
    private static void itemQuad(RemixCapturingConsumer consumer, PoseStack.Pose pose) {
        consumer.putBulkData(pose, bakedQuad(0xFFFFFFFF),
                new float[]{1.0f, 1.0f, 1.0f, 1.0f},
                1.0f, 1.0f, 1.0f, 1.0f,
                new int[]{0, 0, 0, 0}, OverlayTexture.NO_OVERLAY, false);
    }

    /** 每个物品使用独立姿态，因为绘制各物品时会分别将变换压栈。 */
    private static PoseStack.Pose poseAt(float x) {
        PoseStack stack = new PoseStack();
        stack.translate(x, 0.0f, 0.0f);
        return stack.last();
    }

    @Test
    void theBlockItemLayerIsSampledAsEachPartOpens() {
        // 一只手拿玻璃，另一只手拿冰，中间还有一把剑，都可能由同一个图层提交。
        // 因此要在开始每个部件时分别记下当时的上下文。
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        context.setBlockItemLayer(BlockTextureManager.L_GLASS);
        itemQuad(consumer, poseAt(0.0f));
        context.setBlockItemLayer(BlockTextureManager.L_TRANS);
        itemQuad(consumer, poseAt(1.0f));
        context.setBlockItemLayer(EntityRenderContext.NO_BLOCK_ITEM);
        itemQuad(consumer, poseAt(2.0f));
        consumer.finishOpenVertex();

        assertEquals(3, consumer.getPartCount());
        assertEquals(BlockTextureManager.L_GLASS, consumer.getPartBlockItemLayer(0));
        assertEquals(BlockTextureManager.L_TRANS, consumer.getPartBlockItemLayer(1));
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, consumer.getPartBlockItemLayer(2));
    }

    @Test
    void whetherAHeldItemIsDousedIsSampledAsEachPartOpens() {
        // 一只手里熄灭的火把和另一只手里的方块可能通过同一图层提交，这项判断也必须按部件记录。
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        context.setHeldItemDoused(true);
        itemQuad(consumer, poseAt(0.0f));
        context.setHeldItemDoused(false);
        itemQuad(consumer, poseAt(1.0f));
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertTrue(consumer.isPartDoused(0));
        assertFalse(consumer.isPartDoused(1));
    }

    @Test
    void cuboidPartsOverwriteAStaleDousedAnswer() {
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        context.setHeldItemDoused(true);
        itemQuad(consumer, poseAt(0.0f));
        consumer.finishOpenVertex();
        assertTrue(consumer.isPartDoused(0));
        consumer.clear();

        consumer.acceptCuboid(quads(1), 0xFFFFFFFF, new Matrix4f(), null);

        assertEquals(1, consumer.getPartCount());
        assertFalse(consumer.isPartDoused(0));
    }

    /**
     * 模拟下一个实体取得的池化消费者。清理后，前两个槽位仍保留先前物品实体写入的判断结果，
     * 上下文也仍指向一个半透明方块。
     */
    private static RemixCapturingConsumer clearedWithStaleBlockItemAnswers() {
        EntityRenderContext context = EntityRenderContext.get();
        context.begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        context.setBlockItemLayer(BlockTextureManager.L_TRANS);
        itemQuad(consumer, poseAt(0.0f));
        itemQuad(consumer, poseAt(1.0f));
        consumer.finishOpenVertex();
        assertEquals(BlockTextureManager.L_TRANS, consumer.getPartBlockItemLayer(0));
        assertEquals(BlockTextureManager.L_TRANS, consumer.getPartBlockItemLayer(1));
        consumer.clear();
        return consumer;
    }

    @Test
    void cuboidPartsOverwriteAStaleBlockItemAnswer() {
        // 所有开始部件的位置都必须写入各自的结果。即使上下文仍然指向方块，长方体也要写入 NO_BLOCK_ITEM。
        RemixCapturingConsumer consumer = clearedWithStaleBlockItemAnswers();

        consumer.acceptCuboid(quads(1), 0xFFFFFFFF, new Matrix4f(), null);
        consumer.replayCuboidPart(quads(1), 0xFFFFFFFF, 0, null);

        assertEquals(2, consumer.getPartCount());
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, consumer.getPartBlockItemLayer(0));
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, consumer.getPartBlockItemLayer(1));
    }

    @Test
    void stripPartsOverwriteAStaleBlockItemAnswer() {
        // 池可以将清理过的消费者重新绑定到任何图层，包括三角带。
        // 流式提交的三角带顶点绝不来自烘焙的物品四边形。
        RemixCapturingConsumer consumer = clearedWithStaleBlockItemAnswers();
        consumer.reinit(null, true, EntityTopology.TRIANGLE_STRIP, true);

        Matrix4f first = new Matrix4f();
        Matrix4f second = new Matrix4f().translate(1.0f, 0.0f, 0.0f);
        for (int i = 0; i < 3; i++) {
            consumer.addVertex(first, i, 0.0f, 0.0f).setColor(255, 255, 255, 255);
        }
        for (int i = 0; i < 3; i++) {
            consumer.addVertex(second, i, 0.0f, 0.0f).setColor(255, 255, 255, 255);
        }
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, consumer.getPartBlockItemLayer(0));
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, consumer.getPartBlockItemLayer(1));
    }

    // 受伤与引信点燃时的覆盖层

    @Test
    void defaultOverlayLeavesTheVertexColourAlone() {
        assertEquals(0xFF3366CC,
                RemixCapturingConsumer.applyEntityOverlay(0xFF3366CC, OverlayTexture.NO_OVERLAY));
    }

    @Test
    void damageOverlayTintsTowardsRedAndKeepsAlpha() {
        int hurt = OverlayTexture.pack(0.0f, true);

        // mix(red, white, 178/255) 保持红色分量满值，另外两个分量低于满值。
        assertEquals(0x80FFB2B2, RemixCapturingConsumer.applyEntityOverlay(0x80FFFFFF, hurt));
    }

    @Test
    void whiteFlashBrightensByItsRampAndIsIdentityAtTheStartOfIt() {
        int fullFlash = OverlayTexture.pack(1.0f, false);
        int noFlash = OverlayTexture.pack(0.0f, false);

        assertEquals(0xFFC0C0C0, RemixCapturingConsumer.applyEntityOverlay(0xFF000000, fullFlash));
        assertEquals(0xFF000000, RemixCapturingConsumer.applyEntityOverlay(0xFF000000, noFlash));
    }

    @Test
    void streamedVertexCarriesTheDamageTintIntoItsColour() {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);

        consumer.addVertex(0.0f, 0.0f, 0.0f);
        consumer.setColor(0xFFFFFFFF);
        consumer.setOverlay(OverlayTexture.pack(0.0f, true));
        consumer.setNormal(0.0f, 1.0f, 0.0f);

        assertEquals(0xFFFFB2B2, consumer.getColors()[0]);
    }

    /**
     * 在 {@code pose} 下的 XY 平面生成扁平锯齿形三角带。
     * 共 {@code count} 个顶点，颜色均为 {@code argb}，没有法线，与拴绳传入时一致。
     */
    private static void emitFlatStrip(RemixCapturingConsumer consumer, Matrix4f pose,
                                      int count, int argb) {
        for (int v = 0; v < count; v++) {
            consumer.addVertex(pose, v / 2, v % 2, 0.0f).setColor(argb);
        }
    }

    private static void assertFacesNegativeZ(RemixCapturingConsumer consumer, int from, int to) {
        for (int i = from; i < to; i++) {
            assertEquals(0.0f, consumer.getNx()[i], 1.0e-5f, "nx of vertex " + i);
            assertEquals(0.0f, consumer.getNy()[i], 1.0e-5f, "ny of vertex " + i);
            assertEquals(-1.0f, consumer.getNz()[i], 1.0e-5f, "nz of vertex " + i);
        }
    }

    @Test
    void stripNormalsFollowTheWindingOfTheirOwnPart() {
        // buildIndices 在各部件的首个顶点处重新开始交替绕序。
        // 若部件起始绝对索引为奇数，法线也必须相对此起点生成，否则第二个部件所有面都会翻转。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);

        emitFlatStrip(consumer, new Matrix4f(), 3, 0xFFFFFFFF);
        emitFlatStrip(consumer, new Matrix4f().translate(0.0f, 2.0f, 0.0f), 4, 0xFFFFFFFF);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(3, consumer.getPartStart(1));
        assertFacesNegativeZ(consumer, 0, 7);
    }

    @Test
    void aStripUnderOnePivotIsOnePart() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);

        emitFlatStrip(consumer, new Matrix4f(), 5, 0xFFFFFFFF);
        consumer.finishOpenVertex();

        assertEquals(1, consumer.getPartCount());
        assertEquals(0, consumer.getPartStart(0));
        assertEquals(5, consumer.getPartVertexCount(0));
        assertEquals(0, consumer.getPartBone(0));
        assertNull(consumer.getPartSides(0), "captured strip geometry must not claim a cuboid");
    }

    @Test
    void aStripPivotChangeStartsANewPart() {
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);

        emitFlatStrip(consumer, new Matrix4f(), 3, 0xFFFFFFFF);
        emitFlatStrip(consumer, new Matrix4f().translate(0.0f, 2.0f, 0.0f), 4, 0xFFFFFFFF);
        consumer.finishOpenVertex();

        assertEquals(2, consumer.getPartCount());
        assertEquals(0, consumer.getPartStart(0));
        assertEquals(3, consumer.getPartVertexCount(0));
        assertEquals(0, consumer.getPartBone(0));
        assertEquals(3, consumer.getPartStart(1));
        assertEquals(4, consumer.getPartVertexCount(1));
        assertEquals(1, consumer.getPartBone(1));
    }

    @Test
    void identicalStripsHashTheSame() {
        // 这一段结束时才合入哈希，此时初始法线已写入。同一条三角带的两次捕获必须完全一致。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer first = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);
        RemixCapturingConsumer second = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);

        emitFlatStrip(first, new Matrix4f(), 4, 0xFF3366CC);
        first.finishOpenVertex();
        emitFlatStrip(second, new Matrix4f(), 4, 0xFF3366CC);
        second.finishOpenVertex();

        assertEquals(first.getPartHash(0), second.getPartHash(0));
    }

    @Test
    void aStripColourIsFoldedIntoItsHash() {
        // 无纹理三角带的整个表面由颜色决定，因此颜色也参与标识几何体。
        EntityRenderContext.get().begin(true);
        RemixCapturingConsumer white = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);
        RemixCapturingConsumer oneRedVertex = new RemixCapturingConsumer(
                null, true, EntityTopology.TRIANGLE_STRIP, true);

        emitFlatStrip(white, new Matrix4f(), 4, 0xFFFFFFFF);
        white.finishOpenVertex();
        Matrix4f pose = new Matrix4f();
        for (int v = 0; v < 4; v++) {
            oneRedVertex.addVertex(pose, v / 2, v % 2, 0.0f).setColor(v == 2 ? 0xFFFF0000 : 0xFFFFFFFF);
        }
        oneRedVertex.finishOpenVertex();

        assertNotEquals(white.getPartHash(0), oneRedVertex.getPartHash(0));
    }

    // 单个长方体的迭代器
    //
    // ModelPartMixin 为只含一个长方体的部件借用该迭代器，返回 null 时回退到原版迭代器。
    // 这里的借出规则防止 renderCuboids 重入时遍历到其他部件的长方体。

    private static ModelPart.Cube cuboid() {
        return new ModelPart.Cube(0, 0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f,
                0.0f, 0.0f, 0.0f, false, 16.0f, 16.0f, EnumSet.allOf(Direction.class));
    }

    @Test
    void theSingletonIteratorYieldsItsCuboidOnceAndIsFreeAgainAfterwards() {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        ModelPart.Cube cuboid = cuboid();

        Iterator<ModelPart.Cube> iterator = consumer.acquireSingletonCuboidIterator(cuboid);

        assertNotNull(iterator);
        assertTrue(iterator.hasNext());
        assertSame(cuboid, iterator.next());
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
        assertSame(iterator, consumer.acquireSingletonCuboidIterator(cuboid),
                "next() releases the slot and the consumer hands out the same instance");
    }

    @Test
    void aPendingSingletonIteratorIsNotHandedOutAgain() {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        ModelPart.Cube first = cuboid();
        Iterator<ModelPart.Cube> pending = consumer.acquireSingletonCuboidIterator(first);
        assertNotNull(pending);

        assertNull(consumer.acquireSingletonCuboidIterator(cuboid()));

        assertSame(first, pending.next(), "a refused acquire must not overwrite the pending cuboid");
    }

    @Test
    void clearFreesAPendingSingletonIterator() {
        RemixCapturingConsumer consumer = new RemixCapturingConsumer(null, true);
        assertNotNull(consumer.acquireSingletonCuboidIterator(cuboid()));

        consumer.clear();

        assertNotNull(consumer.acquireSingletonCuboidIterator(cuboid()));
    }
}
