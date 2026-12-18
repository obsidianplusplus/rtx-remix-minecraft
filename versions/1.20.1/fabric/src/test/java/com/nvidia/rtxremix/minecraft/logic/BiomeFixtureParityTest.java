/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BiomeFixtureParityTest {
    @Test
    void biomeNamesMatchTheBootstrappedRegistry() {
        assertEquals(MinecraftGameplayFrameContext.vanillaBiomeNames(), BiomeFixtures.vanillaNames());
    }
}
