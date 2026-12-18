/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.UvMapping;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EntityCapture26Test {
    @Test
    void bakedCubeUsesWorldUnitsUntransformedNormalsAndMappedTextureCoordinates() {
        var vertices = new ModelPart.Vertex[] {
                new ModelPart.Vertex(16, 8, -4, 0, 0), new ModelPart.Vertex(32, 8, -4, 1, 0),
                new ModelPart.Vertex(32, 16, -4, 1, 1), new ModelPart.Vertex(16, 16, -4, 0, 1)
        };
        var faces = new ModelPart.Polygon[] {new ModelPart.Polygon(vertices, new Vector3f(0, 0, 1))};
        UvMapping uv = new UvMapping() {
            @Override public float getU(float u) { return 0.25f + 0.25f * u; }
            @Override public float getV(float v) { return 0.5f + 0.25f * v; }
        };
        var layer = new CapturedLayer26();
        layer.cube(faces, uv, 3, 0xff123456);
        assertSame(faces, layer.getPartSides(0));
        assertSame(uv, layer.getPartSprite(0));
        assertEquals(3, layer.getPartBone(0));
        assertEquals(4, layer.getPartVertexCount(0));
        assertEquals(0, layer.getVertexCount());
        var scratch = new CapturedLayer26();
        scratch.emitCuboid(layer.getPartSides(0), layer.getPartTint(0), 0, layer.getPartSprite(0), 0.125f);
        assertEquals(4, scratch.getVertexCount());
        assertEquals(1f, scratch.getPx()[0]);
        assertEquals(0.5f, scratch.getPy()[0]);
        assertEquals(-0.125f, scratch.getPz()[0]);
        assertEquals(1f, scratch.getNz()[2]);
        assertEquals(0.25f, scratch.getTu()[0]);
        assertEquals(0.5f, scratch.getTu()[1]);
        assertEquals(0.75f, scratch.getTv()[3]);
        assertEquals(0xff123456, scratch.getColors()[2]);
    }

    @Test
    void firstPersonCancelsInverseCameraRotationAndPreservesOpticalScale() {
        Matrix4f rotation = new Matrix4f().rotationYXZ(0.5f, -1.5f, 0.25f);
        Matrix4f corrected = new Matrix4f();
        EntityCapture26.viewCorrection(corrected, 0.5f, 90f, rotation);
        corrected.mul(new Matrix4f(rotation).invert());
        Vector3f p = corrected.transformPosition(new Vector3f(1, 1, -1));
        assertEquals(2f * EntityRenderContext.VIEW_MODEL_SCALE, p.x(), 1e-6f);
        assertEquals(2f * EntityRenderContext.VIEW_MODEL_SCALE, p.y(), 1e-6f);
        assertEquals(-EntityRenderContext.VIEW_MODEL_SCALE, p.z(), 1e-6f);
        EntityCapture26.viewCorrection(corrected, Float.NaN, 0f, new Matrix4f());
        assertEquals(EntityRenderContext.VIEW_MODEL_SCALE, corrected.m00());
    }

    @Test
    void storingPivotsUsesRowMajorAffineOrderAndFrameResetDropsAllOwners() {
        var frame = new EntityCapture26.Capture();
        frame.owner = new Object();
        var key = EntityTextureKey.of("test", "player.png");
        var base = frame.layer(key, EntitySurfaceMode.CUTOUT);
        assertSame(base, frame.layer(key, EntitySurfaceMode.CUTOUT));
        assertNotSame(base, frame.layer(key, EntitySurfaceMode.EMISSIVE));
        for (int i = 0; i < 30; i++) {
            assertEquals(i, frame.bone(new Matrix4f().translation(i, 5, -7).scale(2, 3, 4)));
            assertArrayEquals(new float[] {2, 0, 0, i, 0, 3, 0, 5, 0, 0, 4, -7},
                    java.util.Arrays.copyOfRange(frame.boneData(), i * 12, i * 12 + 12));
        }
        frame.reset();
        assertNull(frame.owner());
        assertTrue(frame.layers().isEmpty());
        assertEquals(0, frame.boneCount());
        assertSame(base, frame.layer(key, EntitySurfaceMode.CUTOUT));
    }

    @Test
    void overlayAndSurfaceClassificationMatchTheVanillaModelPass() {
        int tint = 0x804080c0;
        assertEquals(tint, EntityCapture26.overlay(tint, 10 << 16));
        int hurt = EntityCapture26.overlay(tint, 3 << 16);
        assertEquals(tint >>> 24, hurt >>> 24);
        assertTrue(((hurt >>> 16) & 255) > ((tint >>> 16) & 255));
        assertTrue((hurt & 255) < (tint & 255));
        assertEquals(EntitySurfaceMode.EMISSIVE, EntityCapture26.surface("eyes", true, false));
        assertEquals(EntitySurfaceMode.CUTOUT, EntityCapture26.surface("entity_translucent", true, true));
        assertEquals(EntitySurfaceMode.TRANSLUCENT, EntityCapture26.surface("entity_translucent", true, false));
    }
}
