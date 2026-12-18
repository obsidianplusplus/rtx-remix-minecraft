/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class BlockTextureManagerStainedGlassTest {
    @Test
    void viewModelRetainsOpticalDepthAndSharesTheAnimatedResourcePackChannels() {
        var world = BlockTextureManager.buildAtlasTransMaterialInfo(31L, 32L, 33L, 14f, false);
        var held = BlockTextureManager.buildAtlasTransMaterialInfo(31L, 32L, 33L, 14f, true);
        var ordinary = world.translucentExt;
        var scaled = held.translucentExt;
        assertEquals(0.35f, ordinary.transmittanceMeasurementDistance);
        assertEquals(0.035f, scaled.transmittanceMeasurementDistance, 1e-7f);
        // 分别模拟一个方块及一块薄玻璃板。光程与测量距离之比决定透射强度。
        for (float thickness : new float[] {1f, 2f / 16f}) {
            assertEquals(thickness / ordinary.transmittanceMeasurementDistance,
                    thickness * EntityRenderContext.VIEW_MODEL_SCALE / scaled.transmittanceMeasurementDistance,
                    1e-6f);
        }
        assertEquals(ordinary.refractiveIndex, scaled.refractiveIndex);
        assertEquals(0, scaled.useDiffuseLayer);
        assertEquals(31L, scaled.transmittanceTexture);
        assertEquals(world.albedoTexture, held.albedoTexture);
        assertEquals(world.normalTexture, held.normalTexture);
        assertEquals(world.emissiveTexture, held.emissiveTexture);
        assertEquals(world.emissiveIntensity, held.emissiveIntensity);
    }

    @Test
    void missingViewModelMaterialFallsBackToTheWorldMaterialWithoutReplacingIt() throws Exception {
        var manager = new BlockTextureManager(null, null);
        var field = BlockTextureManager.class.getDeclaredField("atlasMaterials");
        field.setAccessible(true);
        var layers = (RemixMaterial[]) field.get(manager);
        var world = new RemixMaterial(new MaterialInfo());
        var held = new RemixMaterial(new MaterialInfo());
        layers[BlockTextureManager.L_TRANS] = world;
        assertSame(world, manager.getViewModelStainedGlassMaterial());
        var special = BlockTextureManager.class.getDeclaredField("viewModelStainedGlassMaterial");
        special.setAccessible(true);
        special.set(manager, held);
        assertSame(held, manager.getViewModelStainedGlassMaterial());
        assertSame(world, manager.getAtlasMaterial(BlockTextureManager.L_TRANS));
    }
}
