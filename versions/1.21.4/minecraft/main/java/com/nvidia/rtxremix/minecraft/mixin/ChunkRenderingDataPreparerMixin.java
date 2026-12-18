/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.google.common.collect.Queues;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.terrain.visibility.RenderableChunksBuffers;
import com.nvidia.rtxremix.minecraft.terrain.visibility.TimeSlicedWorkQueue;
import com.nvidia.rtxremix.minecraft.terrain.visibility.VisibilityGraphBuffers;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.SectionOcclusionGraph.GraphStorage;
import net.minecraft.client.renderer.SectionOcclusionGraph.Node;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 由原版八叉树决定近处、远处可见区段。完整遍历在后台执行，增量遍历按帧分摊。 */
@Mixin(SectionOcclusionGraph.class)
public abstract class ChunkRenderingDataPreparerMixin {
    private static final ExecutorService rtxremix$visibilityExecutor =
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "RTX Remix chunk visibility");
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                return thread;
            });
    private final TimeSlicedWorkQueue<Object> rtxremix$propagationQueue =
            new TimeSlicedWorkQueue<>(1_500_000L, 64, System::nanoTime);
    private BlockingQueue<?> rtxremix$propagationSeeds;

    // 必须等上一次遍历结束后再更换缓冲区，防止后台仍在向旧数组写入。
    @Inject(method = "waitAndReset", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;viewArea:Lnet/minecraft/client/renderer/ViewArea;"))
    private void rtxremix$resetStorage(ViewArea area, CallbackInfo ci) {
        rtxremix$propagationQueue.clear();
        rtxremix$propagationSeeds = null;
        VisibilityGraphBuffers.configure(area == null ? 0 : area.sections.length);
    }

    @ModifyArg(method = "scheduleFullUpdate", at = @At(value = "INVOKE", remap = false,
            target = "Ljava/util/concurrent/CompletableFuture;runAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"),
            index = 1)
    private Executor rtxremix$selectExecutor(Executor vanilla) {
        return MinecraftRuntime.isRtxEnabled() ? rtxremix$visibilityExecutor : vanilla;
    }

    @Redirect(method = "runUpdates", at = @At(value = "NEW",
            target = "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;Lnet/minecraft/core/Direction;I)Lnet/minecraft/client/renderer/SectionOcclusionGraph$Node;"))
    private Node rtxremix$reuseNode(RenderSection section, Direction direction, int step,
            GraphStorage storage, Vec3 camera, Queue<Node> queue, boolean cull,
            Consumer<RenderSection> onVisible, LongOpenHashSet emptySections) {
        return ((RenderableChunksBuffers) storage).rtxremix$infoPool().acquire(section, direction, step);
    }

    // 即使没有新种子，前一帧的待处理节点仍须继续传播。
    @Redirect(
            method = "runPartialUpdate",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/concurrent/BlockingQueue;isEmpty()Z",
                    ordinal = 0
            ))
    private boolean rtxremix$noPropagationWork(BlockingQueue<?> seeds) {
        if (!MinecraftRuntime.isRtxEnabled()) {
            return seeds.isEmpty();
        }
        rtxremix$dropForeignPropagationWork(seeds);
        return seeds.isEmpty() && !rtxremix$propagationQueue.hasPendingWork();
    }

    @Redirect(
            method = "runPartialUpdate",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/common/collect/Queues;newArrayDeque()Ljava/util/ArrayDeque;",
                    remap = false
            ))
    private ArrayDeque<Object> rtxremix$propagationWorkQueue() {
        if (!MinecraftRuntime.isRtxEnabled()) {
            rtxremix$propagationQueue.clear();
            return Queues.newArrayDeque();
        }
        rtxremix$propagationQueue.beginSlice();
        return rtxremix$propagationQueue;
    }

    /** 原版发布新的可见性图后，不能继续处理属于旧图的种子。 */
    private void rtxremix$dropForeignPropagationWork(BlockingQueue<?> seeds) {
        if (rtxremix$propagationSeeds != seeds) {
            rtxremix$propagationQueue.clear();
            rtxremix$propagationSeeds = seeds;
        }
    }

}
