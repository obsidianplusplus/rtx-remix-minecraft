/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTextureManagerIceTest {
    @Test
    void iceUsesAlbedoAlphaAndRoughNonmetalHighlightsWithoutRefraction() {
        var material = BlockTextureManager.buildIceMaterialInfo(17L, 0L, 0L, 100f);
        assertEquals(17L, material.albedoTexture);
        assertNull(material.translucentExt);
        var ice = material.opaqueExt;
        assertNotNull(ice);
        assertEquals(0, ice.useDrawCallAlphaState);
        assertEquals(1, ice.blendType_hasvalue);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA, ice.blendType_value);
        assertEquals(1f, ice.opacityConstant);
        assertEquals(0f, ice.metallicConstant);
        assertTrue(ice.roughnessConstant >= 0.35f && ice.roughnessConstant <= 0.6f);
    }

    @Test
    void failedIceMaterialCreationKeepsTheBlockVisibleWithoutReplacingOtherMaterials() throws Exception {
        var manager = new BlockTextureManager(null, null);
        var field = BlockTextureManager.class.getDeclaredField("atlasMaterials");
        field.setAccessible(true);
        var layers = (RemixMaterial[]) field.get(manager);
        var solid = new RemixMaterial(new MaterialInfo());
        var tintedGlass = new RemixMaterial(new MaterialInfo());
        var ice = new RemixMaterial(new MaterialInfo());
        layers[BlockTextureManager.L_TRANS] = tintedGlass;
        assertSame(tintedGlass, manager.atlasMaterial(BlockTextureManager.L_ICE));
        layers[BlockTextureManager.L_SOLID] = solid;
        assertSame(solid, manager.atlasMaterial(BlockTextureManager.L_ICE));
        layers[BlockTextureManager.L_ICE] = ice;
        assertSame(ice, manager.atlasMaterial(BlockTextureManager.L_ICE));
        assertSame(solid, manager.atlasMaterial(BlockTextureManager.L_SOLID));
        assertSame(tintedGlass, manager.atlasMaterial(BlockTextureManager.L_TRANS));
    }

    @Test
    void resourcePackChannelsRemainSharedWithoutOverwritingIceRoughness() {
        var material = BlockTextureManager.buildIceMaterialInfo(71L, 72L, 73L, 12f);
        assertEquals(71L, material.albedoTexture);
        assertEquals(72L, material.normalTexture);
        assertEquals(73L, material.emissiveTexture);
        assertEquals(12f, material.emissiveIntensity);
        assertEquals(0L, material.opaqueExt.roughnessTexture);
        assertEquals(0L, material.opaqueExt.metallicTexture);
        assertEquals(BlockTextureManager.buildIceMaterialInfo(17L, 0L, 0L, 0f).opaqueExt.roughnessConstant,
                material.opaqueExt.roughnessConstant);
    }
}
