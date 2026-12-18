/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 外壳层的部件与下层保持间隔，同时必须维持外壳封闭。
 * 若各面只沿自己的法线移动，在其他图层后手持信标时，发光透镜会沿每条边露出亮线。
 * 若只焊接共有角点，火把平片的每段连续纹素旁都会露出背面内侧。
 */
class RemixEntitySubmitterShellOffsetTest {

    private static final float DEPTH = 0.0005f;
    private static final float EPSILON = 1.0e-9f;
    private static final int NO_CARD = RemixCapturingConsumer.NO_VERTICES;

    /** 单位立方体的六个轴对齐四边形，各自带面法线，模拟长方体和烘焙四边形的输入。 */
    private static float[][] unitCube() {
        float[] px = new float[24], py = new float[24], pz = new float[24];
        float[] nx = new float[24], ny = new float[24], nz = new float[24];
        int v = 0;
        for (int axis = 0; axis < 3; axis++) {
            for (int side = 0; side < 2; side++) {
                for (int corner = 0; corner < 4; corner++) {
                    float a = (corner & 1) == 0 ? 0f : 1f;
                    float b = (corner & 2) == 0 ? 0f : 1f;
                    float fixed = side == 0 ? 0f : 1f;
                    float[] p = new float[3];
                    p[axis] = fixed;
                    p[(axis + 1) % 3] = a;
                    p[(axis + 2) % 3] = b;
                    px[v] = p[0]; py[v] = p[1]; pz[v] = p[2];
                    nx[v] = axis == 0 ? (side == 0 ? -1f : 1f) : 0f;
                    ny[v] = axis == 1 ? (side == 0 ? -1f : 1f) : 0f;
                    nz[v] = axis == 2 ? (side == 0 ? -1f : 1f) : 0f;
                    v++;
                }
            }
        }
        return new float[][] {px, py, pz, nx, ny, nz};
    }

    private static float[][] offsets(float[][] cube, int start, int count, float depth) {
        float[] ox = new float[count], oy = new float[count], oz = new float[count];
        RemixEntitySubmitter.shellOffsets(cube[0], cube[1], cube[2], cube[3], cube[4], cube[5],
                start, count, depth, EntityTopology.QUADS, NO_CARD, ox, oy, oz);
        return new float[][] {ox, oy, oz};
    }

    @Test
    void sharedCornersOfABoxStayTogether() {
        float[][] cube = unitCube();
        float[][] o = offsets(cube, 0, 24, DEPTH);
        // 角点 (x, y, z) 的三个分量都取自 {0, 1}，移动方向沿对角线朝外。
        // 汇聚于该角点的三个顶点偏移相同，因此边缘不会裂开。
        for (int i = 0; i < 24; i++) {
            float sx = cube[0][i] == 0f ? -DEPTH : DEPTH;
            float sy = cube[1][i] == 0f ? -DEPTH : DEPTH;
            float sz = cube[2][i] == 0f ? -DEPTH : DEPTH;
            assertEquals(sx, o[0][i], EPSILON, "x of vertex " + i);
            assertEquals(sy, o[1][i], EPSILON, "y of vertex " + i);
            assertEquals(sz, o[2][i], EPSILON, "z of vertex " + i);
        }
    }

    @Test
    void negativeZeroMeetsPositiveZero() {
        float[][] cube = unitCube();
        // 烘焙四边形给出 0f 的位置，长方体生成器可能给出 -0f。
        for (int i = 0; i < 24; i++) if (cube[0][i] == 0f && i % 2 == 0) cube[0][i] = -0f;
        float[][] o = offsets(cube, 0, 24, DEPTH);
        for (int i = 0; i < 24; i++) {
            float sx = cube[0][i] == 0f ? -DEPTH : DEPTH;
            assertEquals(sx, o[0][i], EPSILON, "x of vertex " + i);
        }
    }

    @Test
    void aLoneQuadMovesAlongItsNormal() {
        float[][] cube = unitCube();
        // 顶点 16 到 19 单独构成 -Z 面。
        float[][] o = offsets(cube, 16, 4, DEPTH);
        for (int i = 0; i < 4; i++) {
            assertEquals(0f, o[0][i], EPSILON);
            assertEquals(0f, o[1][i], EPSILON);
            assertEquals(-DEPTH, o[2][i], EPSILON);
        }
    }

    @Test
    void coplanarNeighboursCountTheirSharedNormalOnce() {
        // 位于 z = 0 平面上的两个四边形，共用 x = 1 这条边。
        float[] px = {0, 1, 1, 0, 1, 2, 2, 1};
        float[] py = {0, 0, 1, 1, 0, 0, 1, 1};
        float[] pz = new float[8];
        float[] nx = new float[8], ny = new float[8];
        float[] nz = {1, 1, 1, 1, 1, 1, 1, 1};
        float[] ox = new float[8], oy = new float[8], oz = new float[8];
        RemixEntitySubmitter.shellOffsets(px, py, pz, nx, ny, nz, 0, 8, DEPTH, EntityTopology.QUADS, NO_CARD, ox, oy, oz);
        for (int i = 0; i < 8; i++) {
            assertEquals(DEPTH, oz[i], EPSILON, "vertex " + i);
        }
    }

    @Test
    void aZeroThicknessSheetGrowsIntoAThinBox() {
        // 长方体在 z 方向厚度为零，两个大面重合且法线相反，四个侧面四边形面积为零。原版鱼鳍即这样构造。
        float[] px = {0, 1, 1, 0,  0, 1, 1, 0,  0, 0, 0, 0,  1, 1, 1, 1,  0, 1, 1, 0,  0, 1, 1, 0};
        float[] py = {0, 0, 1, 1,  0, 0, 1, 1,  0, 1, 1, 0,  0, 1, 1, 0,  0, 0, 0, 0,  1, 1, 1, 1};
        float[] pz = new float[24];
        float[] nx = {0, 0, 0, 0,  0, 0, 0, 0,  -1, -1, -1, -1,  1, 1, 1, 1,  0, 0, 0, 0,  0, 0, 0, 0};
        float[] ny = {0, 0, 0, 0,  0, 0, 0, 0,  0, 0, 0, 0,  0, 0, 0, 0,  -1, -1, -1, -1,  1, 1, 1, 1};
        float[] nz = {1, 1, 1, 1,  -1, -1, -1, -1,  0, 0, 0, 0,  0, 0, 0, 0,  0, 0, 0, 0,  0, 0, 0, 0};
        float[] ox = new float[24], oy = new float[24], oz = new float[24];
        RemixEntitySubmitter.shellOffsets(px, py, pz, nx, ny, nz, 0, 24, DEPTH, EntityTopology.QUADS, NO_CARD, ox, oy, oz);
        // 两个大面仍各自沿自身方向偏移，因此薄片变成厚度为 2 × DEPTH 的盒子。
        for (int i = 0; i < 8; i++) {
            assertEquals(nz[i] * DEPTH, oz[i], EPSILON, "z of vertex " + i);
            assertEquals(px[i] == 0f ? -DEPTH : DEPTH, ox[i], EPSILON, "x of vertex " + i);
            assertEquals(py[i] == 0f ? -DEPTH : DEPTH, oy[i], EPSILON, "y of vertex " + i);
        }
    }

    @Test
    void facesMeetingAtAnAngleKeepTheirSharedEdgeSealed() {
        // 两个四边形共用 x = 1 的边，一面朝 +X，另一面按 (-0.6, 0.8, 0) 后倾。
        // 即使构成钝角，共有顶点也仍然要一起移动。
        float[] px = {1, 1, 1, 1,  1, 1, 0.4f, 0.4f};
        float[] py = {0, 1, 1, 0,  0, 1, 1.8f, 0.8f};
        float[] pz = {0, 0, 1, 1,  0, 0, 0, 0};
        float[] nx = {1, 1, 1, 1,  -0.6f, -0.6f, -0.6f, -0.6f};
        float[] ny = {0, 0, 0, 0,  0.8f, 0.8f, 0.8f, 0.8f};
        float[] nz = new float[8];
        float[] ox = new float[8], oy = new float[8], oz = new float[8];
        RemixEntitySubmitter.shellOffsets(px, py, pz, nx, ny, nz, 0, 8, DEPTH, EntityTopology.QUADS, NO_CARD, ox, oy, oz);
        // 顶点 0 与 4 共用 (1, 0, 0)，顶点 1 与 5 共用 (1, 1, 0)。
        assertEquals(ox[0], ox[4], EPSILON);
        assertEquals(oy[0], oy[4], EPSILON);
        assertEquals(ox[1], ox[5], EPSILON);
        assertEquals(oy[1], oy[5], EPSILON);
        assertEquals(0.4f * DEPTH, ox[0], EPSILON);
        assertEquals(0.8f * DEPTH, oy[0], EPSILON);
    }

    @Test
    void aSliverStandingMidFaceTravelsWithThatFace() {
        // T 形接缝中，薄片位于两个较大面的中部，没有共用顶点。
        // 薄片的边必须跟随相应的面移动，否则接缝会裂开。
        float thickness = 1f / 16;
        float[] px = {0, 1, 1, 0,  0, 1, 1, 0,  0.4f, 0.6f, 0.6f, 0.4f};
        float[] py = {0, 0, 1, 1,  0, 0, 1, 1,  0.5f, 0.5f, 0.5f, 0.5f};
        float[] pz = {0, 0, 0, 0,  thickness, thickness, thickness, thickness,  0, 0, thickness, thickness};
        float[] nx = new float[12];
        float[] ny = {0, 0, 0, 0,  0, 0, 0, 0,  1, 1, 1, 1};
        float[] nz = {-1, -1, -1, -1,  1, 1, 1, 1,  0, 0, 0, 0};
        float[] ox = new float[12], oy = new float[12], oz = new float[12];
        RemixEntitySubmitter.shellOffsets(px, py, pz, nx, ny, nz, 0, 12, DEPTH, EntityTopology.QUADS, NO_CARD, ox, oy, oz);
        for (int i = 0; i < 4; i++) assertEquals(-DEPTH, oz[i], EPSILON, "front vertex " + i);
        for (int i = 4; i < 8; i++) assertEquals(DEPTH, oz[i], EPSILON, "back vertex " + i);
        // 窄条沿自身法线上移，两条边分别跟随其所在的面移动。
        for (int i = 8; i < 12; i++) {
            assertEquals(DEPTH, oy[i], EPSILON, "sliver vertex " + i);
            assertEquals(0f, ox[i], EPSILON, "sliver vertex " + i);
        }
        assertEquals(-DEPTH, oz[8], EPSILON);
        assertEquals(-DEPTH, oz[9], EPSILON);
        assertEquals(DEPTH, oz[10], EPSILON);
        assertEquals(DEPTH, oz[11], EPSILON);
    }

    @Test
    void aCardThickensButNeverMovesInItsPlane() {
        // 通过正面把相同几何体识别为物品平片时，窄条的边仍要跟随所在面移动，但窄条不再沿自身法线抬起。
        // 与它重合的纹理透明边缘无法一起抬起，二者之间会露出一条可见后方内容的细缝。
        float thickness = 1f / 16;
        float[] px = {0, 1, 1, 0,  0, 1, 1, 0,  0.4f, 0.6f, 0.6f, 0.4f};
        float[] py = {0, 0, 1, 1,  0, 0, 1, 1,  0.5f, 0.5f, 0.5f, 0.5f};
        float[] pz = {0, 0, 0, 0,  thickness, thickness, thickness, thickness,  0, 0, thickness, thickness};
        float[] nx = new float[12];
        float[] ny = {0, 0, 0, 0,  0, 0, 0, 0,  1, 1, 1, 1};
        float[] nz = {-1, -1, -1, -1,  1, 1, 1, 1,  0, 0, 0, 0};
        float[] ox = new float[12], oy = new float[12], oz = new float[12];
        RemixEntitySubmitter.shellOffsets(px, py, pz, nx, ny, nz, 0, 12, DEPTH,
                EntityTopology.QUADS, 0, ox, oy, oz);
        for (int i = 0; i < 12; i++) {
            assertEquals(0f, ox[i], EPSILON, "x of vertex " + i);
            assertEquals(0f, oy[i], EPSILON, "y of vertex " + i);
        }
        for (int i = 0; i < 4; i++) assertEquals(-DEPTH, oz[i], EPSILON, "front vertex " + i);
        for (int i = 4; i < 8; i++) assertEquals(DEPTH, oz[i], EPSILON, "back vertex " + i);
        assertEquals(-DEPTH, oz[8], EPSILON);
        assertEquals(-DEPTH, oz[9], EPSILON);
        assertEquals(DEPTH, oz[10], EPSILON);
        assertEquals(DEPTH, oz[11], EPSILON);
    }

    @Test
    void aStripWeldsSharedPositionsOnly() {
        // 三角带没有可依附的四边形。传入立方体的顶点时仍需焊接完全重合的角点，使三角带围成的管道保持封闭。
        float[][] cube = unitCube();
        float[] ox = new float[24], oy = new float[24], oz = new float[24];
        RemixEntitySubmitter.shellOffsets(cube[0], cube[1], cube[2], cube[3], cube[4], cube[5],
                0, 24, DEPTH, EntityTopology.TRIANGLE_STRIP, NO_CARD, ox, oy, oz);
        for (int i = 0; i < 24; i++) {
            assertEquals(cube[0][i] == 0f ? -DEPTH : DEPTH, ox[i], EPSILON, "x of vertex " + i);
            assertEquals(cube[1][i] == 0f ? -DEPTH : DEPTH, oy[i], EPSILON, "y of vertex " + i);
            assertEquals(cube[2][i] == 0f ? -DEPTH : DEPTH, oz[i], EPSILON, "z of vertex " + i);
        }
    }

    @Test
    void theBaseLayerDoesNotMove() {
        float[][] cube = unitCube();
        float[][] o = offsets(cube, 0, 24, 0f);
        for (int i = 0; i < 24; i++) {
            assertEquals(0f, o[0][i]);
            assertEquals(0f, o[1][i]);
            assertEquals(0f, o[2][i]);
        }
    }
}
