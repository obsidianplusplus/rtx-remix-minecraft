/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class BlockTextureManagerWaterLifetimeTest {
    @Test
    void stillWaterRetainsOpticalPropertiesWithoutAnimatedNormals() {
        BlockTextureManager manager = new BlockTextureManager(null, null);
        var lake = manager.buildWaterSurfaceMaterialInfo(1L, 2L);
        var still = manager.buildWaterSurfaceMaterialInfo(1L, 0L);
        assertEquals(2L, lake.normalTexture);
        assertEquals(10, lake.spriteSheetRow);
        assertEquals(12, lake.spriteSheetCol);
        assertEquals(20, lake.spriteSheetFps);
        assertEquals(0L, still.normalTexture);
        assertEquals(1, still.spriteSheetRow);
        assertEquals(1, still.spriteSheetCol);
        assertEquals(0, still.spriteSheetFps);
        assertEquals(lake.albedoTexture, still.albedoTexture);
        var expected = lake.translucentExt;
        var actual = still.translucentExt;
        assertEquals(expected.refractiveIndex, actual.refractiveIndex);
        assertEquals(expected.transmittanceColor.x, actual.transmittanceColor.x);
        assertEquals(expected.transmittanceColor.y, actual.transmittanceColor.y);
        assertEquals(expected.transmittanceColor.z, actual.transmittanceColor.z);
        assertEquals(expected.transmittanceMeasurementDistance, actual.transmittanceMeasurementDistance);
    }

    @Test
    void reloadDropsBothWaterSurfaceHandles() throws Exception {
        BlockTextureManager manager = new BlockTextureManager(null, null);
        var lake = new RemixMaterial(manager.buildWaterSurfaceMaterialInfo(1L, 2L));
        var still = new RemixMaterial(manager.buildWaterSurfaceMaterialInfo(1L, 0L));
        Field animatedField = BlockTextureManager.class.getDeclaredField("waterSurfaceMaterial");
        Field stillField = BlockTextureManager.class.getDeclaredField("stillWaterMaterial");
        animatedField.setAccessible(true);
        stillField.setAccessible(true);
        animatedField.set(manager, lake);
        stillField.set(manager, still);
        assertSame(lake, manager.materialForBucket("water"));
        assertSame(still, manager.materialForBucket("still_water"));
        manager.cleanup();
        assertNull(manager.materialForBucket("water"));
        assertNull(manager.materialForBucket("still_water"));
    }

    @Test
    void reloadPreservesWaterNormalsButRendererCleanupReleasesThem() throws Exception {
        BlockTextureManager manager = new BlockTextureManager(null, null);
        ByteBuffer pixels = DirectBufferPool.acquire(2);
        pixels.put((byte) 128).put((byte) 128).flip();
        RemixTexture texture = new RemixTexture(
                1, 1, TextureFormat.RG8_UNORM, TexturePurpose.NORMAL_OTH, pixels);

        Field field = BlockTextureManager.class.getDeclaredField("waterNormalTexture");
        field.setAccessible(true);
        field.set(manager, texture);
        Method cleanup = BlockTextureManager.class.getDeclaredMethod("cleanup", boolean.class);
        cleanup.setAccessible(true);

        cleanup.invoke(manager, false);
        assertSame(texture, field.get(manager));
        assertFalse(texture.isDeleted());

        cleanup.invoke(manager, true);
        assertNull(field.get(manager));
        assertTrue(texture.isDeleted());
    }
}
