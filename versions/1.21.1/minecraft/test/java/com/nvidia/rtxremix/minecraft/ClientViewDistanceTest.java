/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ClientViewDistanceTest {

    @Test
    void withoutAClientTheAccessorFallsBackToTwelveChunks() {
        // 无窗口测试没有 MinecraftClient，因此所有调用者都能看到访问器的回退值。
        assertEquals(12, ClientViewDistance.chunks());
        assertEquals(192.0, ClientViewDistance.blocks());
    }
}
