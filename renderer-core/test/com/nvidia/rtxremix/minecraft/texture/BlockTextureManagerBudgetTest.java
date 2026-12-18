/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTextureManagerBudgetTest {
    @Test
    void ordinaryAtlasKeepsMaterialChannels() {
        assertTrue(BlockTextureManager.fitsMaterialBudget(4096, 4096, 2L << 30));
        assertTrue(BlockTextureManager.fitsMaterialBudget(8192, 4096, 4L << 30));
    }

    @Test
    void veryLargeAtlasLimitsGpuUploadsEvenWithLargeHeap() {
        assertFalse(BlockTextureManager.fitsMaterialBudget(16384, 16384, 32L << 30));
        assertFalse(BlockTextureManager.fitsMaterialBudget(8192, 8192, 8L << 30));
        assertFalse(BlockTextureManager.fitsMaterialBudget(65536, 65536, Long.MAX_VALUE));
    }

    @Test
    void respectsHeapBudgetAtBoundary() {
        long required = 23L * 4096 * 4096;
        assertTrue(BlockTextureManager.fitsMaterialBudget(4096, 4096, 2 * required));
        assertFalse(BlockTextureManager.fitsMaterialBudget(4096, 4096, 2 * required - 1));
    }
}
