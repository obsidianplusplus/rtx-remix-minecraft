/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;




/**
 * 材质缓存保存记录对象，查询时使用可变键。HashMap 调用 probe.equals(stored)，且要求哈希值相等。
 * 两种键的实现若不一致，所有查询都会失败，导致每一层实体渲染都被悄然丢弃。
 */
class EntityMaterialKeyTest {

    private static final EntityTextureKey TEX =
            EntityTextureKey.of("minecraft", "textures/entity/cow/cow.png");

    @Test
    void lookupProbeAgreesWithTheStoredRecordOnHashAndEquality() {
        RemixEntitySubmitter.EntityMaterialKey stored =
                new RemixEntitySubmitter.EntityMaterialKey(TEX, EntitySurfaceMode.CUTOUT);
        RemixEntitySubmitter.EntityMaterialLookupKey probe =
                new RemixEntitySubmitter.EntityMaterialLookupKey().set(TEX, EntitySurfaceMode.CUTOUT);

        assertEquals(stored.hashCode(), probe.hashCode());
        assertTrue(probe.equals(stored));
    }

    @Test
    void surfaceModeSeparatesMaterialsOnOneTexture() {
        RemixEntitySubmitter.EntityMaterialLookupKey probe =
                new RemixEntitySubmitter.EntityMaterialLookupKey().set(TEX, EntitySurfaceMode.CUTOUT);

        assertFalse(probe.equals(
                new RemixEntitySubmitter.EntityMaterialKey(TEX, EntitySurfaceMode.TRANSLUCENT)));
    }
}
