/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ItemCardTest {
    @Test
    void cutsSeparateBladesAndRetainsInnerWalls() {
        ItemCard card = card(5, 2, true, true, false, false, true,
                                   false, true, false, false, true);
        assertArrayEquals(new int[]{0, 2, 4, 5}, card.walls[10]);
        assertArrayEquals(new int[]{0, 1}, card.walls[12]);
        assertArrayEquals(new int[]{1, 2, 4, 5}, card.walls[13]);
        assertArrayEquals(new int[]{1, 2}, card.walls[1]);
        assertArrayEquals(new int[]{0, 2}, card.walls[6]);
    }

    @Test
    void keepsEdgesFromDifferentAnimationFrames() {
        byte[] edges = new byte[2];
        ItemCard.mergeFrame(new boolean[]{true, false}, edges, 2, 1);
        ItemCard.mergeFrame(new boolean[]{false, true}, edges, 2, 1);
        ItemCard card = ItemCard.build(new boolean[2], edges, 2, 1);
        assertArrayEquals(new int[]{0, 0, 2, 1}, card.faces);
        assertArrayEquals(new int[]{0, 1}, card.walls[1]);
        assertArrayEquals(new int[]{0, 1}, card.walls[2]);
    }

    @Test
    void allowsMoreThan192RectanglesButBoundsWholeCard() {
        boolean[] mask = new boolean[64 * 64];
        for (int i = 0; i < 256; i++) mask[128 * (i / 32) + 2 * (i % 32)] = true;
        ItemCard card = card(64, 64, mask);
        assertEquals(256 * 4, card.faces.length);
        mask[63 * 64] = true;
        assertSame(ItemCard.ORIGINAL, card(64, 64, mask));
    }

    private static ItemCard card(int w, int h, boolean... mask) {
        byte[] edges = new byte[mask.length];
        ItemCard.mergeFrame(mask, edges, w, h);
        return ItemCard.build(mask, edges, w, h);
    }
}
