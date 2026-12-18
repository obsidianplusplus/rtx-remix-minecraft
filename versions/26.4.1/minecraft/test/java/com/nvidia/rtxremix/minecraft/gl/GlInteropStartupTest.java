/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.nvidia.rtxremix.InteropInfo;
import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.minecraft.gl.MinecraftOpenGlGraphicsIntegration.requireInteropExtensions;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 不创建图形上下文，验证互操作前的能力和句柄检查。 */
class GlInteropStartupTest {
    @Test
    void absentImageIgnoresFormatButValidHandleRequiresStorage() {
        for (long invalid : new long[]{0, -1}) {
            assertTrue(GlInterop.checkedFormat(invalid, 0, 0, 0, -1) == 0);
        }
        int format = com.nvidia.rtxremix.TextureFormat.RGBA8_UNORM;
        assertThrows(IllegalArgumentException.class, () -> GlInterop.checkedFormat(1, 0, 4, 4, format));
        assertThrows(IllegalArgumentException.class, () -> GlInterop.checkedFormat(1, 64, 0, 4, format));
        assertThrows(IllegalArgumentException.class, () -> GlInterop.checkedFormat(1, 64, 4, 4, -1));
        assertTrue(GlInterop.checkedFormat(1, 64, 4, 4, format) != 0);
    }

    @Test
    void requiresTimelineEvenWhenWin32SharingIsSupported() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> requireInteropExtensions(true, true, false));
        assertTrue(error.getMessage().contains("GL_NV_timeline_semaphore"));
        assertThrows(IllegalStateException.class, () -> requireInteropExtensions(false, true, true));
        assertThrows(IllegalStateException.class, () -> requireInteropExtensions(true, false, true));
        assertDoesNotThrow(() -> requireInteropExtensions(true, true, true));
    }

    @Test
    void rejectsInvalidSemaphoreHandlesBeforeEitherImport() {
        for (long invalid : new long[]{0L, -1L}) {
            InteropInfo info = new InteropInfo();
            info.dxvkDoneSemaphore_Handle = invalid;
            info.clientDoneSemaphore_Handle = 42L;
            assertThrows(IllegalArgumentException.class, () -> new GlInterop(info));

            info.dxvkDoneSemaphore_Handle = 42L;
            info.clientDoneSemaphore_Handle = invalid;
            assertThrows(IllegalArgumentException.class, () -> new GlInterop(info));
        }
    }
}
