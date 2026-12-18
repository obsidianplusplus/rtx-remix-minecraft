/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证烘焙的末地传送门纹理块接近原版着色器的效果且完全不透明。
 * 为使图案能够无缝重复，需要使用整数格点。测试限制取整后每层缩放和旋转偏离原版的幅度。
 */
class EndPortalSurfaceTest {

    @Test
    void layerLatticesMatchHandComputedSteps() {
        // 按 rendertype_end_portal.fsh 跨两个屏幕的范围手算。第 1 层缩放 8.5、旋转 20 度，
        // 第 2 层为 8 和 44 度，第 13 层为 2.5 和 212 度。第 15 层旋转整圈的整数倍，缩放 1.5 向上取整为 2。
        assertArrayEquals(new int[] {8, 3}, EndPortalSurface.layerLattice(1));
        assertArrayEquals(new int[] {6, 6}, EndPortalSurface.layerLattice(2));
        assertArrayEquals(new int[] {-2, -1}, EndPortalSurface.layerLattice(13));
        assertArrayEquals(new int[] {2, 0}, EndPortalSurface.layerLattice(15));
    }

    @Test
    void everyLayerLatticeStaysCloseToVanillasScaleAndRotation() {
        for (int layer = 1; layer <= EndPortalSurface.GATEWAY_LAYERS; layer++) {
            int[] lattice = EndPortalSurface.layerLattice(layer);
            double scale = (4.5 - layer / 4.0) * EndPortalSurface.SCREENS_PER_TILE;
            double angle = Math.toRadians((layer * layer * 4321.0 + layer * 9.0) * 2.0);

            double length = Math.hypot(lattice[0], lattice[1]);
            assertTrue(length > 0, "layer " + layer + " must repeat at least once");
            assertTrue(Math.abs(length / scale - 1) <= 0.34,
                    "layer " + layer + " scale " + length + " vs " + scale);
            double turn = Math.atan2(lattice[1], lattice[0]) - angle;
            double wrapped = Math.toDegrees(Math.atan2(Math.sin(turn), Math.cos(turn)));
            assertTrue(Math.abs(wrapped) <= 15, "layer " + layer + " turned " + wrapped);
        }
    }

    @Test
    void bakeSumsEveryTintedLayerAndIsOpaque() {
        EndPortalSurface.Image black = new EndPortalSurface.Image(new int[] {0x000000}, 1, 1);
        EndPortalSurface.Image grey = new EndPortalSurface.Image(new int[] {0x404040}, 1, 1);
        byte[] rgba = EndPortalSurface.bake(black, grey, EndPortalSurface.PORTAL_LAYERS, 4);

        // 天空为黑色时，rendertype_end_portal.fsh 对 15 层求和，每个像素等于灰度乘以 COLORS[0..14] 之和。
        // 红、绿、蓝分量的和分别为 1.275264、2.347789、2.499272，乘以 64/255 后，
        // 在 0 到 255 范围内分别为 81.6、150.3 和 160.0。
        assertEquals(4 * 4 * 4, rgba.length);
        for (int i = 0; i < rgba.length; i += 4) {
            assertEquals(82, rgba[i] & 0xFF);
            assertEquals(150, rgba[i + 1] & 0xFF);
            assertEquals(160, rgba[i + 2] & 0xFF);
            assertEquals(255, rgba[i + 3] & 0xFF);
        }
    }

    @Test
    void desaturatePullsEachTexelTowardItsLumaAndKeepsAlpha() {
        // 颜色 (0, 100, 200) 的亮度为 0.7152 × 100 + 0.0722 × 200 = 85.96。
        byte[] rgba = {0, 100, (byte) 200, (byte) 0xFF};
        EndPortalSurface.desaturate(rgba, 0.5f);
        assertEquals(43, rgba[0] & 0xFF);
        assertEquals(93, rgba[1] & 0xFF);
        assertEquals(143, rgba[2] & 0xFF);
        assertEquals(255, rgba[3] & 0xFF);
    }

    @Test
    void bakeRepeatsWithoutASeam() {
        // 让每个纹素取值都不同。若有一层在整块纹理中未重复整数次，
        // 某个采样点与相隔一整块的对应点就会得到不同颜色。
        int width = 16;
        int[] rgb = new int[width * width];
        for (int i = 0; i < rgb.length; i++) rgb[i] = (int) ((i * 2654435761L) & 0xFFFFFF);
        EndPortalSurface.Image noise = new EndPortalSurface.Image(rgb, width, width);

        // 采样点避开对角线。若 x 等于 y，某些层的格点项相消，恰好落在偏移值上。
        // 其中几层的偏移值位于纹素边缘，x + 1 的末位就能决定采样落在哪一侧。
        double[][] points = {{0.0123, 0.2718}, {0.2718, 0.5772}, {0.5772, 0.9137},
                {0.9137, 0.0123}, {0.3141, 0.7071}};
        for (double[] p : points) {
            double x = p[0];
            double y = p[1];
            int here = EndPortalSurface.shade(noise, noise, EndPortalSurface.GATEWAY_LAYERS, x, y);
            assertEquals(here, EndPortalSurface.shade(
                    noise, noise, EndPortalSurface.GATEWAY_LAYERS, x + 1, y), "x " + x + ", y " + y);
            assertEquals(here, EndPortalSurface.shade(
                    noise, noise, EndPortalSurface.GATEWAY_LAYERS, x, y + 1), "x " + x + ", y " + y);
        }
    }
}
