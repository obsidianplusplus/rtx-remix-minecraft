/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.VertexConsumer;

/** 1.21 在写入法线时提交顶点，新顶点默认使用不透明白色。 */
abstract class CaptureVertexInput implements VertexConsumer {
    protected final int initialVertexColor() {
        return 0xffffffff;
    }
}
