/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemixFirstPersonPassTest {

    /** 距离原点一百万格，此处 float 的相邻可表示值相差约 6 厘米。 */
    private static final Vec3 FAR_CAMERA = new Vec3(1_000_000.3, 70.2, -1_000_000.3);
    private static final double PRECISION = 1.0e-4;

    private static RenderOrigin originAt(Vec3 camera) {
        RenderOrigin origin = new RenderOrigin((ox, oy, oz) -> ErrorCode.SUCCESS);
        origin.update(new Object(), camera.x, camera.y, camera.z);
        return origin;
    }

    @Test
    void blockAtlasComparisonUsesLoaderNeutralTextureIdentity() {
        assertTrue(RemixFirstPersonPass.isBlockAtlasTexture(
                EntityTextureKey.of("minecraft", "textures/atlas/blocks.png")));
        assertTrue(RemixFirstPersonPass.isBlockAtlasTexture(
                new EntityTextureKey(
                        "minecraft", "textures/atlas/blocks.png", new Object())));
        assertFalse(RemixFirstPersonPass.isBlockAtlasTexture(
                EntityTextureKey.of("minecraft", "textures/entity/player/wide/steve.png")));
    }

    @Test
    void heldLightAnchorIsReturnedInWorldCoordinatesAtFullPrecision() {
        RenderOrigin origin = originAt(FAR_CAMERA);
        Transform cameraToWorld = new Transform();
        cameraToWorld.setTranslation(origin.relativeX(FAR_CAMERA.x),
                origin.relativeY(FAR_CAMERA.y), origin.relativeZ(FAR_CAMERA.z));
        // 相机空间看向负 Z 轴，偏航角为零时面向世界正 Z 轴。
        cameraToWorld.set(0, 0, -1.0f);
        cameraToWorld.set(2, 2, -1.0f);
        Vec3 anchor = RemixFirstPersonPass.transformPoint(cameraToWorld, origin, 0.0f, 0.0f, -1.0f);

        assertEquals(FAR_CAMERA.x, anchor.x, PRECISION);
        assertEquals(FAR_CAMERA.y, anchor.y, PRECISION);
        assertEquals(FAR_CAMERA.z + 1.0, anchor.z, PRECISION);
    }
}
