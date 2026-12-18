/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.visibility.VisibilityGraphBuffers;
import com.nvidia.rtxremix.minecraft.terrain.visibility.TimeSlicedWorkQueue;
import com.nvidia.rtxremix.minecraft.terrain.visibility.RenderableChunksBuffers;
import com.nvidia.rtxremix.minecraft.terrain.visibility.HierarchicalFrustumCuller;
import com.nvidia.rtxremix.minecraft.terrain.visibility.FarChunkProbe;
import com.nvidia.rtxremix.minecraft.terrain.visibility.ChunkSlotMoveLog;
import com.nvidia.rtxremix.minecraft.terrain.visibility.ChunkInfoPool;
import com.nvidia.rtxremix.minecraft.terrain.visibility.BuiltChunkFrustumIndexBuild;
import com.nvidia.rtxremix.minecraft.terrain.visibility.BuiltChunkFrustumIndex;
import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.google.common.collect.Queues;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import org.joml.FrustumIntersection;
import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.SectionOcclusionGraph.GraphStorage;
import net.minecraft.client.renderer.SectionOcclusionGraph.Node;
import net.minecraft.client.renderer.SectionOcclusionGraph.SectionToNodeMap;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.phys.Vec3;

/** 将完整可见性遍历移到低优先级线程，为增量传播安排逐帧预算，并用可修正的视锥索引筛选区段。 */
@Mixin(SectionOcclusionGraph.class)
public abstract class ChunkRenderingDataPreparerMixin {
    @Shadow
    @Final
    private AtomicReference<?> currentGraph;

    /** 必须按原版顺序访问邻居，否则可见集合可能变化。 */
    @Shadow
    @Final
    private static Direction[] DIRECTIONS;

    /** 远处区段的射线步长按区段对角线长度向上取整。 */
    @Shadow
    @Final
    private static double CEILED_SECTION_DIAGONAL;

    @Shadow
    private ViewArea viewArea;

    /** 沿用原版邻居查询，视距或世界高度以外返回空值。 */
    @Shadow
    protected abstract SectionRenderDispatcher.RenderSection getRelativeFrom(
            BlockPos cameraSectionOrigin, SectionRenderDispatcher.RenderSection chunk, Direction direction);

    /** 按原版规则检查两个区段起点之间的水平视距。 */
    @Shadow
    protected abstract boolean isInViewDistance(BlockPos cameraSectionOrigin, BlockPos origin);

    /** 启用 rtxremix.vanillaVisibilityWalk 可切回原版遍历，配合可见集合日志检查相同相机下的结果。 */
    private static final boolean rtxremix$VANILLA_WALK = Boolean.getBoolean("rtxremix.vanillaVisibilityWalk");
    private static final boolean rtxremix$LOG_VISIBLE_SET = Boolean.getBoolean("rtxremix.logVisibleSet");
    private static long rtxremix$lastVisibleSetSignature;
    private static final ExecutorService rtxremix$visibilityExecutor =
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "RTX Remix chunk visibility");
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                return thread;
            });

    private static final ThreadLocal<BuiltChunkFrustumIndexBuild> rtxremix$frustumIndexBuild =
            new ThreadLocal<>();

    private volatile BuiltChunkFrustumIndex rtxremix$frustumIndex;

    /** 已退役索引的剔除器归还池中，一份供已发布索引使用，另一份供后台填充。 */
    private final ConcurrentLinkedQueue<HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection>> rtxremix$cullerPool =
            new ConcurrentLinkedQueue<>();

    /** 限制每帧的可见性增量传播时间，保留最低处理数量，避免繁忙帧完全停止推进。 */
    private static final long rtxremix$PROPAGATION_BUDGET_NANOS = 1_500_000L;
    private static final int rtxremix$PROPAGATION_MINIMUM_POLLS = 64;

    /** 跨帧保留种子和未完成的节点；更换可见性图或存储时立即清空。 */
    private final TimeSlicedWorkQueue<Object> rtxremix$propagationQueue = new TimeSlicedWorkQueue<>(
            rtxremix$PROPAGATION_BUDGET_NANOS, rtxremix$PROPAGATION_MINIMUM_POLLS, System::nanoTime);
    /** 用种子队列标识产生这些待处理节点的可见性状态。 */
    private BlockingQueue<?> rtxremix$propagationSeeds;

    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$storageScope = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$frustumScope = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$prepareScope = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$graphScope = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$seedScope = new ThreadLocal<>();
    private static final ThreadLocal<ArrayDeque<ProfileScope>> rtxremix$walkScope = new ThreadLocal<>();

    @Inject(method = "waitAndReset", at = @At("HEAD"))
    private void rtxremix$storageHead(ViewArea storage, CallbackInfo ci) {
        rtxremix$open(rtxremix$storageScope, "ChunkVisibility.setStorage");
        // 原版随后将创建空状态，先按新存储容量调整缓冲区。
        VisibilityGraphBuffers.configure(storage != null ? storage.sections.length : 0);
    }

    @Inject(method = "waitAndReset", at = @At("RETURN"))
    private void rtxremix$storageReturn(ViewArea storage, CallbackInfo ci) {
        BuiltChunkFrustumIndex retired = rtxremix$frustumIndex;
        rtxremix$frustumIndex = null;
        if (retired != null) {
            retired.tryRetire();
        }
        // 旧容量只适合原存储，后续构建按实际大小重新分配。
        rtxremix$cullerPool.clear();
        rtxremix$frustumIndexBuild.remove();
        rtxremix$propagationQueue.clear();
        rtxremix$propagationSeeds = null;
        rtxremix$close(rtxremix$storageScope);
    }

    @Inject(method = "addSectionsInFrustum", at = @At("HEAD"), cancellable = true)
    private void rtxremix$frustumHead(Frustum frustum, List<SectionRenderDispatcher.RenderSection> builtChunks, CallbackInfo ci) {
        rtxremix$open(rtxremix$frustumScope, "ChunkVisibility.applyFrustum", rtxremix$sizeOf(builtChunks));
        if (MinecraftRuntime.isRtxEnabled() && rtxremix$applyFrustumIndex(frustum, builtChunks)) {
            rtxremix$captureCount(rtxremix$frustumScope, rtxremix$sizeOf(builtChunks));
            rtxremix$close(rtxremix$frustumScope);
            ci.cancel();
        }
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void rtxremix$frustumReturn(Frustum frustum, List<SectionRenderDispatcher.RenderSection> builtChunks, CallbackInfo ci) {
        rtxremix$captureCount(rtxremix$frustumScope, rtxremix$sizeOf(builtChunks));
        rtxremix$close(rtxremix$frustumScope);
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void rtxremix$prepareHead(
            boolean spectator,
            Camera camera,
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> builtChunks,
            CallbackInfo ci) {
        rtxremix$open(rtxremix$prepareScope, "ChunkVisibility.prepare", rtxremix$sizeOf(builtChunks));
    }

    @Inject(method = "update", at = @At("RETURN"))
    private void rtxremix$prepareReturn(
            boolean spectator,
            Camera camera,
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> builtChunks,
            CallbackInfo ci) {
        rtxremix$close(rtxremix$prepareScope);
    }

    @Redirect(
            method = "scheduleFullUpdate",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/Util;backgroundExecutor()Ljava/util/concurrent/ExecutorService;"
            ))
    private ExecutorService rtxremix$visibilityExecutor() {
        return MinecraftRuntime.isRtxEnabled()
                ? rtxremix$visibilityExecutor
                : Util.backgroundExecutor();
    }

    /** 完整遍历即将构造新状态，轮换到另一套缓冲区，避免改写已发布的状态。 */
    @Dynamic("Synthetic lambda is method_52820 under Fabric intermediary and m_292693_ under Forge SRG")
    @Inject(
            method = {"lambda$scheduleFullUpdate$2", "method_52820", "m_292693_"},
            at = @At("HEAD"),
            remap = false)
    private void rtxremix$beginFrustumIndex(
            Camera camera,
            Vec3 cameraPos,
            boolean spectator,
            CallbackInfo ci) {
        VisibilityGraphBuffers.rotate();
        if (MinecraftRuntime.isRtxEnabled()) {
            rtxremix$frustumIndexBuild.set(new BuiltChunkFrustumIndexBuild(
                    ChunkSlotMoveLog.RENDER_THREAD.sequence(), rtxremix$cullerPool.poll()));
        } else {
            rtxremix$frustumIndexBuild.remove();
            rtxremix$frustumIndex = null;
        }
    }

    // 第二次原子写入发布当前图，其前后的写入负责维护下一张图接收事件的队列。
    @Dynamic("Synthetic lambda is method_52820 under Fabric intermediary and m_292693_ under Forge SRG")
    @Redirect(
            method = {"lambda$scheduleFullUpdate$2", "method_52820", "m_292693_"},
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/concurrent/atomic/AtomicReference;set(Ljava/lang/Object;)V",
                    ordinal = 1
            ),
            remap = false)
    private void rtxremix$publishFrustumIndex(
            AtomicReference<Object> stateReference,
            Object state) {
        BuiltChunkFrustumIndexBuild build = rtxremix$frustumIndexBuild.get();
        rtxremix$frustumIndexBuild.remove();
        // 即使遍历期间槽位发生移动也要发布，渲染线程随后依据移动日志修正索引。
        BuiltChunkFrustumIndex superseded = rtxremix$frustumIndex;
        rtxremix$frustumIndex = build != null ? build.publish(state) : null;
        stateReference.set(state);
        rtxremix$recycle(superseded);
    }

    /** 若渲染线程仍在读取旧索引，延迟归还剔除器。 */
    private void rtxremix$recycle(BuiltChunkFrustumIndex superseded) {
        if (superseded == null) {
            return;
        }
        HierarchicalFrustumCuller<SectionRenderDispatcher.RenderSection> culler = superseded.tryRetire();
        if (culler != null && rtxremix$cullerPool.size() < 2) {
            rtxremix$cullerPool.offer(culler);
        }
    }

    /** 结束当前读取，期间若发生替换则回收旧索引。 */
    private void rtxremix$releaseIndex(BuiltChunkFrustumIndex index) {
        index.release();
        if (rtxremix$frustumIndex != index) {
            rtxremix$recycle(index);
        }
    }

    @Redirect(
            method = "runUpdates",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/LinkedHashSet;add(Ljava/lang/Object;)Z"
            ))
    private boolean rtxremix$indexVisibleChunk(LinkedHashSet<Node> chunks, Object chunkInfo) {
        return rtxremix$visit(chunks, (Node) chunkInfo);
    }

    private boolean rtxremix$visit(LinkedHashSet<Node> chunks, Node chunkInfo) {
        if (!chunks.add(chunkInfo)) {
            return false;
        }

        SectionRenderDispatcher.RenderSection chunk = chunkInfo.section;
        BuiltChunkFrustumIndexBuild build = rtxremix$frustumIndexBuild.get();
        if (build != null) {
            build.add(chunks, chunk);
            return true;
        }

        // 集合匹配后直接登记当前位置，后续移动由日志补偿。
        BuiltChunkFrustumIndex index = rtxremix$frustumIndex;
        if (index != null && index.chunks() == chunks && index.tryAcquire()) {
            try {
                index.add(chunk);
            } finally {
                rtxremix$releaseIndex(index);
            }
        }
        return true;
    }

    @Inject(method = "runPartialUpdate", at = @At("HEAD"))
    private void rtxremix$graphHead(
            boolean spectator,
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> builtChunks,
            Vec3 cameraPos,
            CallbackInfo ci) {
        rtxremix$open(rtxremix$graphScope, "ChunkVisibility.rebuildGraph", rtxremix$sizeOf(builtChunks));
    }

    @Inject(method = "runPartialUpdate", at = @At("RETURN"))
    private void rtxremix$graphReturn(
            boolean spectator,
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> builtChunks,
            Vec3 cameraPos,
            CallbackInfo ci) {
        rtxremix$budgetHit(rtxremix$graphScope, rtxremix$propagationQueue.budgetHit());
        rtxremix$close(rtxremix$graphScope);
    }

    // 即使本帧没有新种子，也要继续排空上次预算用尽时留下的节点。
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

    // 用可跨帧保留的限时队列代替临时双端队列，在本帧预算内推进传播。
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

    /** 待处理节点属于产生它们的图。按本帧实际使用的种子队列验证归属，避免再次读取已变化的发布状态。 */
    private void rtxremix$dropForeignPropagationWork(BlockingQueue<?> seeds) {
        if (rtxremix$propagationSeeds != seeds) {
            rtxremix$propagationQueue.clear();
            rtxremix$propagationSeeds = seeds;
        }
    }

    @Inject(method = "initializeQueueForFullUpdate", at = @At("HEAD"))
    private void rtxremix$seedHead(
            Camera camera,
            Queue<?> queue,
            CallbackInfo ci) {
        rtxremix$open(rtxremix$seedScope, "ChunkVisibility.seedQueue", rtxremix$sizeOf(queue));
    }

    @Inject(method = "initializeQueueForFullUpdate", at = @At("RETURN"))
    private void rtxremix$seedReturn(
            Camera camera,
            Queue<?> queue,
            CallbackInfo ci) {
        rtxremix$close(rtxremix$seedScope);
    }

    /** 复用遍历过程中的区段节点和探测坐标，消除原版远区段判断的逐步分配。 */
    @Inject(method = "runUpdates", at = @At("HEAD"), cancellable = true)
    private void rtxremix$walkVisibleGraph(
            GraphStorage renderableChunks,
            Vec3 cameraPos,
            Queue<Node> queue,
            boolean culling,
            Consumer<SectionRenderDispatcher.RenderSection> chunkConsumer,
            CallbackInfo ci) {
        rtxremix$open(rtxremix$walkScope, "ChunkVisibility.walkVisibleGraph", rtxremix$sizeOf(queue));
        if (!MinecraftRuntime.isRtxEnabled() || rtxremix$VANILLA_WALK) {
            return;
        }
        try {
            rtxremix$walk(renderableChunks, cameraPos, queue, culling, chunkConsumer);
        } finally {
            rtxremix$close(rtxremix$walkScope);
        }
        if (rtxremix$LOG_VISIBLE_SET) rtxremix$logVisibleSet("port", renderableChunks);
        ci.cancel();
    }

    @Inject(method = "runUpdates", at = @At("RETURN"))
    private void rtxremix$walkReturn(
            GraphStorage renderableChunks,
            Vec3 cameraPos,
            Queue<Node> queue,
            boolean culling,
            Consumer<SectionRenderDispatcher.RenderSection> chunkConsumer,
            CallbackInfo ci) {
        rtxremix$close(rtxremix$walkScope);
        if (rtxremix$LOG_VISIBLE_SET) rtxremix$logVisibleSet("vanilla", renderableChunks);
    }

    /** 用区段数量和不依赖遍历顺序的哈希记录可见集合。 */
    private static void rtxremix$logVisibleSet(String walk, GraphStorage renderableChunks) {
        long hash = 0;
        for (Node info : renderableChunks.renderSections) {
            hash += (info.section.getOrigin().asLong() * 0x9E3779B97F4A7C15L) ^ 0x632BE59BD9B4E019L;
        }
        long signature = hash ^ ((long) renderableChunks.renderSections.size() << 48);
        if (signature != rtxremix$lastVisibleSetSignature) {
            rtxremix$lastVisibleSetSignature = signature;
            MinecraftRuntime.LOGGER.info("Visible set ({} walk): {} sections, hash {}",
                    walk, renderableChunks.renderSections.size(), Long.toHexString(hash));
        }
    }

    private void rtxremix$walk(
            GraphStorage renderableChunks,
            Vec3 cameraPos,
            Queue<Node> queue,
            boolean culling,
            Consumer<SectionRenderDispatcher.RenderSection> chunkConsumer) {
        ViewArea storage = viewArea;
        SectionToNodeMap infos = renderableChunks.sectionToNodeMap;
        LinkedHashSet<Node> chunks = renderableChunks.renderSections;
        Long2ObjectMap<List<SectionRenderDispatcher.RenderSection>> unbuiltByChunk = renderableChunks.chunksWaitingForNeighbors;
        ChunkInfoPool infoPool = ((RenderableChunksBuffers) renderableChunks).rtxremix$infoPool();
        Direction[] directions = DIRECTIONS;
        LevelHeightAccessor world = storage.getLevelHeightAccessor();
        BlockPos cameraSectionOrigin = new BlockPos(
                Mth.floor(cameraPos.x / 16.0) * 16,
                Mth.floor(cameraPos.y / 16.0) * 16,
                Mth.floor(cameraPos.z / 16.0) * 16);
        int cameraSectionCenterX = cameraSectionOrigin.getX() + 8;
        int cameraSectionCenterY = cameraSectionOrigin.getY() + 8;
        int cameraSectionCenterZ = cameraSectionOrigin.getZ() + 8;
        // 每次遍历仅需一个可变坐标，供所有远处区段探测步骤复用。
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        FarChunkProbe.GraphLookup graph = (x, y, z) -> {
            SectionRenderDispatcher.RenderSection passed = storage.getRenderSectionAt(probe.set(x, y, z));
            return passed != null && infos.get(passed) != null;
        };

        while (!queue.isEmpty()) {
            Node chunkInfo = queue.poll();
            SectionRenderDispatcher.RenderSection chunk = chunkInfo.section;
            if (rtxremix$visit(chunks, chunkInfo)) {
                chunkConsumer.accept(chunk);
            }
            BlockPos origin = chunk.getOrigin();
            boolean far = Math.abs(origin.getX() - cameraSectionOrigin.getX()) > 60
                    || Math.abs(origin.getY() - cameraSectionOrigin.getY()) > 60
                    || Math.abs(origin.getZ() - cameraSectionOrigin.getZ()) > 60;

            for (Direction direction : directions) {
                SectionRenderDispatcher.RenderSection neighbour = getRelativeFrom(cameraSectionOrigin, chunk, direction);
                if (neighbour == null) {
                    continue;
                }
                if (culling && chunkInfo.hasDirection(direction.getOpposite())) {
                    continue;
                }
                if (culling && chunkInfo.hasSourceDirections()) {
                    SectionRenderDispatcher.CompiledSection data = chunk.getCompiled();
                    boolean visibleThrough = false;
                    for (int i = 0; i < directions.length; i++) {
                        if (chunkInfo.hasSourceDirection(i)
                                && data.facesCanSeeEachother(directions[i].getOpposite(), direction)) {
                            visibleThrough = true;
                            break;
                        }
                    }
                    if (!visibleThrough) {
                        continue;
                    }
                }
                if (culling && far) {
                    BlockPos neighbourOrigin = neighbour.getOrigin();
                    boolean reaches = FarChunkProbe.reachesCamera(
                            neighbourOrigin.getX(), neighbourOrigin.getY(), neighbourOrigin.getZ(),
                            direction.getAxis(),
                            cameraSectionCenterX, cameraSectionCenterY, cameraSectionCenterZ,
                            cameraPos.x, cameraPos.y, cameraPos.z,
                            CEILED_SECTION_DIAGONAL,
                            world.getMaxBuildHeight(), world.getMinBuildHeight(),
                            graph);
                    if (!reaches) {
                        continue;
                    }
                }

                Node neighbourInfo = infos.get(neighbour);
                if (neighbourInfo != null) {
                    neighbourInfo.addSourceDirection(direction);
                    continue;
                }
                Node discovered = infoPool.acquire(neighbour, direction, chunkInfo.step + 1);
                discovered.setDirections(chunkInfo.directions, direction);
                if (neighbour.hasAllNeighbors()) {
                    queue.add(discovered);
                    infos.put(neighbour, discovered);
                } else if (isInViewDistance(cameraSectionOrigin, neighbour.getOrigin())) {
                    infos.put(neighbour, discovered);
                    long chunkKey = ChunkPos.asLong(neighbour.getOrigin());
                    List<SectionRenderDispatcher.RenderSection> unbuilt = unbuiltByChunk.get(chunkKey);
                    if (unbuilt == null) {
                        unbuilt = new ArrayList<>();
                        unbuiltByChunk.put(chunkKey, unbuilt);
                    }
                    unbuilt.add(neighbour);
                }
            }
        }
    }

    private static int rtxremix$sizeOf(List<?> values) {
        return values == null ? -1 : values.size();
    }

    private static int rtxremix$sizeOf(Queue<?> values) {
        return values == null ? -1 : values.size();
    }

    private static void rtxremix$open(ThreadLocal<ArrayDeque<ProfileScope>> holder, String phaseName) {
        rtxremix$open(holder, phaseName, -1);
    }

    private static void rtxremix$open(ThreadLocal<ArrayDeque<ProfileScope>> holder, String phaseName, int captureCount) {
        if (!ProfileScope.isDeepProfilingEnabled()) {
            return;
        }
        ArrayDeque<ProfileScope> stack = holder.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            holder.set(stack);
        }
        ProfileScope scope = ProfileScope.begin(phaseName);
        if (captureCount >= 0) {
            scope.captureCount(captureCount);
        }
        stack.push(scope);
    }

    private static void rtxremix$captureCount(ThreadLocal<ArrayDeque<ProfileScope>> holder, int captureCount) {
        if (!ProfileScope.isDeepProfilingEnabled() || captureCount < 0) {
            return;
        }
        ArrayDeque<ProfileScope> stack = holder.get();
        if (stack != null && !stack.isEmpty()) {
            stack.peek().captureCount(captureCount);
        }
    }

    private static void rtxremix$scannedChunkCount(ThreadLocal<ArrayDeque<ProfileScope>> holder, int scanned) {
        if (!ProfileScope.isDeepProfilingEnabled() || scanned < 0) {
            return;
        }
        ArrayDeque<ProfileScope> stack = holder.get();
        if (stack != null && !stack.isEmpty()) {
            stack.peek().scannedChunkCount(scanned);
        }
    }

    private static void rtxremix$budgetHit(ThreadLocal<ArrayDeque<ProfileScope>> holder, boolean budgetHit) {
        if (!ProfileScope.isDeepProfilingEnabled() || !budgetHit) {
            return;
        }
        ArrayDeque<ProfileScope> stack = holder.get();
        if (stack != null && !stack.isEmpty()) {
            stack.peek().budgetHit(true);
        }
    }

    private static void rtxremix$close(ThreadLocal<ArrayDeque<ProfileScope>> holder) {
        if (!ProfileScope.isDeepProfilingEnabled()) {
            return;
        }
        ArrayDeque<ProfileScope> stack = holder.get();
        if (stack != null && !stack.isEmpty()) {
            ProfileScope scope = stack.pop();
            if (stack.isEmpty()) {
                holder.remove();
            }
            scope.close();
        } else if (stack != null) {
            holder.remove();
        }
    }

    private boolean rtxremix$applyFrustumIndex(
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> builtChunks) {
        BuiltChunkFrustumIndex index = rtxremix$frustumIndex;
        if (index == null || index.state() != currentGraph.get() || !index.tryAcquire()) {
            return false;
        }
        try {
            // 重放上次同步之后发生的槽位移动，确保缓存边界与当前实际区段一致。
            index.reconcile(ChunkSlotMoveLog.RENDER_THREAD);
            rtxremix$scannedChunkCount(rtxremix$frustumScope, index.size());

            FrustumAccessor accessor = (FrustumAccessor) frustum;
            FrustumIntersection intersection = accessor.rtxremix$getFrustumIntersection();
            double frustumX = accessor.rtxremix$getX();
            double frustumY = accessor.rtxremix$getY();
            double frustumZ = accessor.rtxremix$getZ();
            index.forEachVisible(
                    (minX, minY, minZ, maxX, maxY, maxZ) -> {
                        int classification = intersection.intersectAab(
                                (float) (minX - frustumX),
                                (float) (minY - frustumY),
                                (float) (minZ - frustumZ),
                                (float) (maxX - frustumX),
                                (float) (maxY - frustumY),
                                (float) (maxZ - frustumZ));
                        if (classification == FrustumIntersection.INSIDE) {
                            return HierarchicalFrustumCuller.INSIDE;
                        }
                        if (classification == FrustumIntersection.INTERSECT) {
                            return HierarchicalFrustumCuller.INTERSECT;
                        }
                        return HierarchicalFrustumCuller.OUTSIDE;
                    },
                    chunk -> frustum.isVisible(chunk.getBoundingBox()),
                    builtChunks::add);
            return true;
        } finally {
            rtxremix$releaseIndex(index);
        }
    }
}
