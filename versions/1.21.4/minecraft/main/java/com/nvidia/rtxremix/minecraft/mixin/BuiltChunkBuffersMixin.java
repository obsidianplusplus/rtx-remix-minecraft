/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/** 原版为每个区段的每个地形层保留独立顶点缓冲区，捕获期间只需为切换过程准备共享的临时缓冲区。 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class BuiltChunkBuffersMixin {

    /** 切换期间各渲染层的临时缓冲区，在渲染线程中创建。 */
    private static final Map<RenderType, VertexBuffer> rtxremix$scratchBuffers = new HashMap<>();

    @Redirect(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/stream/Collectors;toMap(Ljava/util/function/Function;Ljava/util/function/Function;)Ljava/util/stream/Collector;"))
    private static <T, K, U> Collector<T, ?, Map<K, U>> rtxremix$layerBuffers(
            Function<? super T, ? extends K> keyMapper,
            Function<? super T, ? extends U> valueMapper) {
        if (!MinecraftRuntime.isRtxEnabled()) {
            return Collectors.toMap(keyMapper, valueMapper);
        }
        // 与区段相同，构造器只在渲染线程上运行。
        if (rtxremix$scratchBuffers.isEmpty()) {
            for (RenderType layer : RenderType.chunkBufferLayers()) {
                rtxremix$scratchBuffers.put(layer, new VertexBuffer(com.mojang.blaze3d.buffers.BufferUsage.STATIC_WRITE));
            }
        }
        return Collector.of(
                () -> Collections.<K, U>emptyMap(),
                (map, element) -> { },
                (left, right) -> left);
    }

    @Inject(method = "getBuffer", at = @At("RETURN"), cancellable = true)
    private void rtxremix$scratchForMissingLayer(RenderType layer, CallbackInfoReturnable<VertexBuffer> cir) {
        if (cir.getReturnValue() == null) {
            cir.setReturnValue(rtxremix$scratchBuffers.get(layer));
        }
    }
}
