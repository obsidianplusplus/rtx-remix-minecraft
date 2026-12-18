/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL21C.*;

/** 模拟 RenderPearl 留下的像素读回设置，测试无需在构建机创建 OpenGL 窗口。 */
class PixelPackStateTest {
    private static final class State implements PixelPackState.Driver {
        final Map<Integer, Integer> values = new HashMap<>(Map.of(
                GL_PIXEL_PACK_BUFFER_BINDING, 19, GL_PACK_ROW_LENGTH, 1920, GL_PACK_ALIGNMENT, 8,
                GL_PACK_SKIP_ROWS, 1, GL_PACK_SKIP_PIXELS, 2, GL_PACK_SWAP_BYTES, GL_TRUE));

        @Override public int get(int key) { return values.get(key); }
        @Override public void store(int key, int value) { values.put(key, value); }
        @Override public void bind(int buffer) { values.put(GL_PIXEL_PACK_BUFFER_BINDING, buffer); }

        // RGBA16F 每像素 8 字节，行长度已是所有合法对齐值的整数倍。
        int requiredBytes(int width, int height) {
            int row = get(GL_PACK_ROW_LENGTH);
            int pixels = (height - 1 + get(GL_PACK_SKIP_ROWS)) * (row == 0 ? width : row)
                    + width + get(GL_PACK_SKIP_PIXELS);
            return pixels * 4 * Short.BYTES;
        }
    }

    @Test
    void resizingTheWindowDoesNotChangeHowManyBytesTheSkyPboReceives() {
        State gl = new State();
        var pack = new PixelPackState(gl);
        int capacity = 256 * 129 * 4 * Short.BYTES;
        for (int width : new int[] {1920, 3840, 96}) {
            gl.store(GL_PACK_ROW_LENGTH, width);
            var saved = Map.copyOf(gl.values);
            if (width > 256) assertTrue(gl.requiredBytes(256, 129) > capacity);
            try (var ignored = pack.begin(42)) {
                assertEquals(42, gl.get(GL_PIXEL_PACK_BUFFER_BINDING));
                assertEquals(capacity, gl.requiredBytes(256, 129));
                assertEquals(0, gl.get(GL_PACK_ROW_LENGTH));
                assertEquals(1, gl.get(GL_PACK_ALIGNMENT));
                assertEquals(GL_FALSE, gl.get(GL_PACK_SWAP_BYTES));
            }
            assertEquals(saved, gl.values);
        }
    }

    @Test
    void cpuReadbackTemporarilyUnbindsPboAndRestoresStateAfterFailure() {
        State gl = new State();
        var saved = Map.copyOf(gl.values);
        var pack = new PixelPackState(gl);
        assertThrows(IllegalArgumentException.class, () -> {
            try (var ignored = pack.begin(0)) {
                assertEquals(0, gl.get(GL_PIXEL_PACK_BUFFER_BINDING));
                assertThrows(IllegalStateException.class, () -> pack.begin(7));
                assertEquals(0, gl.get(GL_PIXEL_PACK_BUFFER_BINDING));
                throw new IllegalArgumentException("模拟目标缓冲区过小");
            }
        });
        assertEquals(saved, gl.values);
    }
}
