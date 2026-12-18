/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionBuildConcurrency;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 1.20.1 在调度器构造时根据逻辑处理器数创建缓冲区，限制其并发上限。 */
@Mixin(ChunkRenderDispatcher.class)
abstract class BlockBufferBuilderPoolMixin {
    // Forge 把缓冲区分配移到了多一个参数的构造器。只匹配处理器数量调用，不固定构造器签名。
    @ModifyExpressionValue(method = "<init>", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Ljava/lang/Runtime;availableProcessors()I"))
    private static int rtxremix$limitBuffers(int processors) {
        return SectionBuildConcurrency.cap(processors);
    }
}
