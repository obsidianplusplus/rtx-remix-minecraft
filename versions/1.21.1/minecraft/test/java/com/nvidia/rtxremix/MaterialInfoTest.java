/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MaterialInfoTest {
    @Test
    void defaultMaterialRepeatsBothAxes() {
        MaterialInfo info = MaterialInfo.builder().build();
        assertEquals(MaterialInfo.WRAP_MODE_REPEAT, info.wrapModeU);
        assertEquals(MaterialInfo.WRAP_MODE_REPEAT, info.wrapModeV);
    }

    @Test
    void wrapModeKeepsAxisOrder() {
        MaterialInfo info = MaterialInfo.builder()
                .wrapMode(MaterialInfo.WRAP_MODE_CLAMP, MaterialInfo.WRAP_MODE_MIRRORED_REPEAT).build();
        assertEquals(MaterialInfo.WRAP_MODE_CLAMP, info.wrapModeU);
        assertEquals(MaterialInfo.WRAP_MODE_MIRRORED_REPEAT, info.wrapModeV);
    }
}
