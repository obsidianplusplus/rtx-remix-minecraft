/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.buffers.BufferUsage;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin {
    @Shadow @Final private BufferUsage usage;

    // 原版 resize 会使后续 write 重新分配显存。对于重复上传的动态顶点，保留足够大的
    // 缓冲区，让 GpuBuffer.write 自行使用 glBufferSubData，避免互操作期间遗留旧存储。
    @Redirect(method = "uploadVertexBuffer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/buffers/GpuBuffer;resize(I)V"))
    private void rtxremix$growVertexBuffer(GpuBuffer buffer, int size) {
        if (usage != BufferUsage.DYNAMIC_WRITE || buffer.size < size) {
            buffer.resize(size);
        }
    }
}
