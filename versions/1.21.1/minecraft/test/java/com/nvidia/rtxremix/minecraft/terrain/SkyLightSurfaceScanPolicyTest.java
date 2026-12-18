/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkyLightSurfaceScanPolicyTest {

    @Test
    void seedingIsOnUnlessTheKillSwitchIsSet() {
        assertTrue(SkyLightSurfaceScanPolicy.seedAllowedFrom(null));
        assertTrue(SkyLightSurfaceScanPolicy.seedAllowedFrom("false"));
        assertFalse(SkyLightSurfaceScanPolicy.seedAllowedFrom("true"));
    }

    @Test
    void seedsOnlyWhenThePacketCarriesTheSurfaceHeightmap() {
        assertTrue(SkyLightSurfaceScanPolicy.seedFromHeightmap(true, true));
        assertFalse(SkyLightSurfaceScanPolicy.seedFromHeightmap(true, false));
        assertFalse(SkyLightSurfaceScanPolicy.seedFromHeightmap(false, true));
    }

    @Test
    void seededScansAreCountedAndDrained() {
        SkyLightSurfaceScanPolicy.drainSeeded();
        SkyLightSurfaceScanPolicy.recordSeeded();
        SkyLightSurfaceScanPolicy.recordSeeded();
        assertEquals(2, SkyLightSurfaceScanPolicy.drainSeeded());
        assertEquals(0, SkyLightSurfaceScanPolicy.drainSeeded());
    }

    @Test
    void aMissingHeightmapIsReportedOnce() {
        // 此标志在进程内全局生效且不会重置，本测试是整个测试套件中唯一设置它的位置。
        assertTrue(SkyLightSurfaceScanPolicy.noteMissingHeightmap());
        assertFalse(SkyLightSurfaceScanPolicy.noteMissingHeightmap());
    }
}
