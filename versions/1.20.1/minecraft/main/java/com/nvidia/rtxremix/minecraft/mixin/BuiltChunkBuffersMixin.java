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
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;

/** 光追开启时不分配原版每层顶点缓冲区。切换模式后重建区段，迟到的上传写入按层复用的临时缓冲区。 */
@Mixin(ChunkRenderDispatcher.RenderChunk.class)
public abstract class BuiltChunkBuffersMixin {

    // 仅在渲染线程收到迟到的上传时创建。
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

        if (rtxremix$scratchBuffers.isEmpty()) {
            for (RenderType layer : RenderType.chunkBufferLayers()) {
                rtxremix$scratchBuffers.put(layer, new VertexBuffer(VertexBuffer.Usage.STATIC));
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
