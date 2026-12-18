/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.minecraft.sky.MinecraftSkyResourceSource;
import com.nvidia.rtxremix.minecraft.texture.MinecraftBlockAtlasSource;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftRuntime26Test {
    @Test
    void onlyOwnCommandsAreHandledLocally() {
        assertTrue(MinecraftRuntime.handles("/rtx"));
        assertTrue(MinecraftRuntime.handles("/RTX status"));
        assertTrue(MinecraftRuntime.handles("/rtx off"));
        assertFalse(MinecraftRuntime.handles("/rtxserver"));
        assertFalse(MinecraftRuntime.handles("/say /rtx"));
        assertFalse(MinecraftRuntime.handles("rtx on"));
    }

    @Test
    void convertsArgbToRgbaWithoutOverwritingAdjacentPixels() {
        byte[] bytes = {9, 0, 0, 0, 0, 7};
        MinecraftBlockAtlasSource.writePixel(bytes, 1, 0x80402010);
        assertArrayEquals(new byte[]{9, 64, 32, 16, -128, 7}, bytes);
    }

    @Test
    void skySnapshotLeavesVanillaBufferPositionAlone() {
        var data = ByteBuffer.allocateDirect(52).order(ByteOrder.nativeOrder());
        data.position(4);
        for (int i = 0; i < 12; i++) data.putFloat(i);
        data.flip().position(4);
        MinecraftSkyResourceSource.captureStars(data);
        assertEquals(4, data.position());
        var sky = new MinecraftSkyResourceSource(Path.of("."));
        var saved = sky.copyStarVertices();
        assertEquals(12, saved.length);
        assertEquals(11f, saved[11]);
        saved[0] = 2;
        assertEquals(0f, sky.copyStarVertices()[0]);
    }
}
