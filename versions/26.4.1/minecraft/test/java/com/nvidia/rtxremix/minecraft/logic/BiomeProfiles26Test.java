/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biomes;
import org.junit.jupiter.api.Test;

final class BiomeProfiles26Test {
    @Test
    void shippedPlainsProfileIsAcceptedForBothLayerSources() {
        for (var source : ConfLayerDriver.LayerSource.values()) {
            var layers = ConfLayerDriver.biomeRowsFromStems(List.of("plains"), source, BiomeProfiles26.names());
            assertEquals(1, layers.size());
            assertEquals("mc.biome.plains", layers.getFirst().name());
            assertEquals("confs/biomes/plains.conf", layers.getFirst().confPath());
        }
    }

    @Test
    void resolvesVanillaBiomeKeysFromThisClientOnly() {
        assertEquals("plains", BiomeProfiles26.path(Biomes.PLAINS));
        assertTrue(BiomeProfiles26.names().contains("pale_garden"));
        assertEquals("the_end", BiomeProfiles26.path(Biomes.THE_END));
        assertNull(BiomeProfiles26.path(null));
        assertNull(BiomeProfiles26.path(ResourceKey.create(Registries.BIOME, Identifier.parse("example:plains"))));
        assertNull(BiomeProfiles26.path(ResourceKey.create(Registries.BIOME, Identifier.parse("minecraft:unknown"))));
        assertNull(BiomeProfiles26.path(ResourceKey.create(Registries.BLOCK, Identifier.parse("minecraft:plains"))));
    }
}
