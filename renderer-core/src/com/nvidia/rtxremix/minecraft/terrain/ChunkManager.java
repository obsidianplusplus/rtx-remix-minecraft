/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.core.terrain.TerrainCategory;
import com.nvidia.rtxremix.core.terrain.TerrainMaterialSet;
import com.nvidia.rtxremix.core.terrain.TerrainProfile;
import com.nvidia.rtxremix.core.terrain.TerrainSectionData;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionMeshData;
import com.nvidia.rtxremix.minecraft.terrain.capture.DirectQuadWriter;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.light.LightEntry;
import com.nvidia.rtxremix.RemixAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 协调从工作线程捕获到区块列资源稳定保留的地形处理流程。相机移动不会改变地形网格的所有权。
 */
public class ChunkManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChunkManager.class);
    public static final int CAT_SOLID       = TerrainCategory.SOLID;
    public static final int CAT_CUTOUT      = TerrainCategory.CUTOUT;
    public static final int CAT_TRANSLUCENT = TerrainCategory.TRANSLUCENT;
    public static final int CAT_OVERLAY     = TerrainCategory.OVERLAY;
    public static final int CAT_COUNT       = TerrainCategory.COUNT;

    /** 用户未指定时的光源剔除距离，单位为区块。 */
    public static final int DEFAULT_LIGHT_CULL_CHUNKS = 8;

    /** 内置火把停止绘制的距离，单位为方块。较亮的光源能照得更远。 */
    public static final int DEFAULT_LIGHT_REACH_BLOCKS = 128;
    public static final int MIN_LIGHT_REACH_BLOCKS = 16;
    public static final int MAX_LIGHT_REACH_BLOCKS = 256;

    private final Host host;
    private final TerrainState terrain;
    private final ColumnPublicationOrchestrator columnPublication;
    private final TerrainLightReconciler lightReconciler;

    private long currentWorldEpoch = Long.MIN_VALUE;

    private final List<BlockDataQueue.QueuedCapture> pending = new ArrayList<>();
    private final List<BlockDataQueue.EvictedSection> evictedSectionScratch = new ArrayList<>();
    private static final int MAX_EVICTED_REFLAGS_PER_FRAME = 128;
    private int pendingCaptureIndex;
    private static final int MAX_SECTION_REMOVALS_PER_FRAME = Math.max(1,
            Integer.getInteger("rtxremix.chunk.maxSectionRemovalsPerFrame", 8));
    private static final int MAX_SECTION_REMOVAL_VALIDATIONS_PER_FRAME = Math.max(
            MAX_SECTION_REMOVALS_PER_FRAME,
            Integer.getInteger("rtxremix.chunk.maxSectionRemovalValidationsPerFrame", 64));
    private final ArrayList<SectionLeftRenderSetQueue.SectionCoord> deferredSectionRemovals =
            new ArrayList<>(MAX_SECTION_REMOVAL_VALIDATIONS_PER_FRAME);
    private static final long MAINTENANCE_TIME_BUDGET_NS = Math.max(250_000L,
            Long.getLong("rtxremix.chunk.maintenanceBudgetNs", 1_000_000L));

    private static final long LIGHT_TIME_BUDGET_NS = Math.max(100_000L,
            Long.getLong("rtxremix.chunk.lightBudgetNs", 750_000L));

    public static final class TerrainDiagnostics {
        public static final TerrainDiagnostics EMPTY =
                new TerrainDiagnostics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        private final int columns;
        private final int columnsPublished;
        private final int columnsWithGeometry;
        private final int columnsMissingGeometry;
        private final int missingGeometrySections;
        private final int retainedPages;
        private final int knownSections;
        private final int pendingBuilds;
        private final int readyMeshes;
        private final int captureQueue;
        private final long pendingMeshBytes;

        public TerrainDiagnostics(
                int columns,
                int columnsPublished,
                int columnsWithGeometry,
                int columnsMissingGeometry,
                int missingGeometrySections,
                int retainedPages,
                int knownSections,
                int pendingBuilds,
                int readyMeshes,
                int captureQueue,
                long pendingMeshBytes) {
            this.columns = columns;
            this.columnsPublished = columnsPublished;
            this.columnsWithGeometry = columnsWithGeometry;
            this.columnsMissingGeometry = columnsMissingGeometry;
            this.missingGeometrySections = missingGeometrySections;
            this.retainedPages = retainedPages;
            this.knownSections = knownSections;
            this.pendingBuilds = pendingBuilds;
            this.readyMeshes = readyMeshes;
            this.captureQueue = captureQueue;
            this.pendingMeshBytes = pendingMeshBytes;
        }

        public int columns() { return columns; }
        public int columnsPublished() { return columnsPublished; }
        public int columnsWithGeometry() { return columnsWithGeometry; }
        public int columnsMissingGeometry() { return columnsMissingGeometry; }
        public int missingGeometrySections() { return missingGeometrySections; }
        public int retainedPages() { return retainedPages; }
        public int knownSections() { return knownSections; }
        public int pendingBuilds() { return pendingBuilds; }
        public int readyMeshes() { return readyMeshes; }
        public int captureQueue() { return captureQueue; }
        public long pendingMeshBytes() { return pendingMeshBytes; }
    }

    private int cntCap = -1, cntLightsCulled, cntLightsDrawn, cntLightsBeyondReach, cntReachable, cntWorkerMem, cntPooledDirectMB,
            cntBucketGrows, cntBucketGrowKB, cntPendingBuilds, cntPendingMeshMB, cntCaptureQueue,
            cntCaptureQueueMB, cntCaptureBackpressure, cntCaptureEvicted, cntLightRebuildsSkipped,
            cntNeighbourReflagsDropped, cntNeighbourReflagsKept, cntIncompleteFirstBuilds, cntPacedChunks,
            cntPacedBacklog, cntChunkApplyUs, cntPacedUnloads, cntPacedUnloadBacklog, cntChunkUnloadUs,
            cntSurfaceScansSeeded, cntReadyMeshes, cntMeshRetireQueue,
            cntMeshRetireMB, cntLightOpsPending, cntLightTasks,
            cntKnownSections, cntColumns, cntPublishedColumns, cntGeometryColumns,
            cntMissingColumns, cntMissingSections, cntRetainedPages,
            cntPagesInstalled, cntInstallBytes, cntInstancesAdded, cntInstancesRemoved,
            cntMeshesDestroyed;
    private int cntFloodIncrementalUs;
    private int perfBfs = -1;
    private volatile TerrainDiagnostics lastTerrainDiagnostics = TerrainDiagnostics.EMPTY;

    // 卸载回调可能一次到达整条区块边界的规模。立即接收所有键，
    // 分批完成会销毁区块列资源的操作。
    private final ConcurrentLinkedQueue<Long> chunkUnloadEvents = new ConcurrentLinkedQueue<>();
    private final LinkedHashSet<Long> pendingColumnUnloads = new LinkedHashSet<>();
    private static final int MAX_COLUMN_UNLOADS_PER_FRAME = Math.max(1,
            Integer.getInteger("rtxremix.chunk.maxColumnUnloadsPerFrame", 4));
    private static final int MAX_COLUMN_UNLOAD_VALIDATIONS_PER_FRAME = 64;
    private static final int ZOMBIE_AUDIT_INTERVAL = 600; // 帧数，在 60 帧每秒时约为 10 秒。
    private static final int ZOMBIE_AUDIT_COLUMNS_PER_FRAME = 64;
    private static final int ZOMBIE_AUDIT_REMOVALS_PER_FRAME = 2;
    private int framesSinceAudit = 0;
    private long terrainFrame;
    /** 用户设置的光源剔除距离，单位为区块。0 表示自动跟随渲染距离。 */
    private int lightCullChunks = DEFAULT_LIGHT_CULL_CHUNKS;
    private int lightReachBlocks = DEFAULT_LIGHT_REACH_BLOCKS;
    private float lightReachThreshold;
    /** TerrainState 当前使用的半径，只在值改变时更新。 */
    private int appliedLightCullChunks = -1;
    private long[] zombieAuditColumns;
    private int zombieAuditCursor;
    private int zombieAuditRemoved;

    // ── 构造 ──

    /** @param renderOrigin 提交地形网格页和光源时使用的参考原点 */
    public ChunkManager(Host host, RenderOrigin renderOrigin) {
        this.host = host;
        lightReachThreshold = TerrainLight.thresholdFor(
                DEFAULT_LIGHT_REACH_BLOCKS, host.torchReferencePower());
        terrain = new TerrainState(DEFAULT_LIGHT_CULL_CHUNKS * 16);
        columnPublication = new ColumnPublicationOrchestrator(
                terrain,
                renderOrigin,
                new ColumnPublicationOrchestrator.Reporter() {
                    @Override
                    public void error(String message, Throwable failure) {
                        LOGGER.error(message, failure);
                    }
                });
        lightReconciler = new TerrainLightReconciler(
                terrain,
                renderOrigin,
                new TerrainLightReconciler.Resolver() {
                    @Override
                    public TerrainLightReconciler.Radiance radiance(LightEntry entry) {
                        return host.resolveRadiance(entry);
                    }
                },
                failure -> LOGGER.warn(
                        "Native block-light operation failed; retaining it for retry",
                        failure));
        LOGGER.info("ChunkManager init");
    }

    public int getLoadedChunkCount() { return terrain.columnCount(); }
    public TerrainDiagnostics getTerrainDiagnostics() { return lastTerrainDiagnostics; }

    /**
     * 按区块数设置光源剔除距离。0 表示自动使用 Minecraft 渲染距离，显式值也不能超过该距离，两项距离滑块规则一致。
     */
    public void setLightCullDistance(int chunks) {
        lightCullChunks = Math.max(0, chunks);
    }

    /** 返回配置的光源剔除距离，单位为区块，0 表示自动。 */
    public int getLightCullDistance() {
        return lightCullChunks;
    }

    /** 根据配置值和渲染距离计算实际用于地形光源剔除的区块数。 */
    static int effectiveLightCullChunks(int userChunks, int viewDistanceChunks) {
        return userChunks == 0 ? viewDistanceChunks : Math.min(userChunks, viewDistanceChunks);
    }

    /**
     * 每帧调用一次，仅在实际半径发生变化时更新 TerrainState。半径变化会使连通性洪泛结果失效，不能每帧重复设置。
     */
    void syncLightCullDistance() {
        int effective = effectiveLightCullChunks(
                lightCullChunks, host.viewDistanceChunks());
        if (effective == appliedLightCullChunks) return;
        appliedLightCullChunks = effective;
        terrain.setLightCullBlocks(effective * 16);
    }

    /**
     * 以方块为单位设置光照范围，即火把停止绘制时与相机的距离。功率为 P 的光源绘制范围为设定距离乘以 sqrt(P / 火把功率)，因此较亮的光源可绘制得更远。
     */
    public void setLightReach(int blocks) {
        lightReachBlocks = Math.max(MIN_LIGHT_REACH_BLOCKS, Math.min(MAX_LIGHT_REACH_BLOCKS, blocks));
        lightReachThreshold = TerrainLight.thresholdFor(
                lightReachBlocks, host.torchReferencePower());
    }

    public int getLightReach() {
        return lightReachBlocks;
    }

    /** 本帧绘制循环采用的权重下限，供测试使用。 */
    float lightReachThreshold() {
        return lightReachThreshold;
    }

    /** 供 {@code /rtx lights} 使用的逐规则光源统计。 */
    public static final class LightRuleStats {
        private final String ruleId;
        private final int total;
        private final int drawn;

        public LightRuleStats(String ruleId, int total, int drawn) {
            this.ruleId = ruleId;
            this.total = total;
            this.drawn = drawn;
        }

        public String ruleId() { return ruleId; }
        public int total() { return total; }
        public int drawn() { return drawn; }
    }

    /**
     * 按规则统计地形光源总数和上一个已完成帧实际绘制的数量，按总数降序排列。只能在渲染线程调用。
     */
    public List<LightRuleStats> lightStatsByRule() {
        Map<String, int[]> counts = new LinkedHashMap<String, int[]>();
        for (TerrainState.ChunkColumn column : terrain.columns()) {
            for (TerrainState.SectionEntry entry : column.sectionEntries()) {
                for (Map.Entry<BlockLightKey, TerrainLight> light : entry.lights().entrySet()) {
                    String ruleId = light.getKey().ruleId();
                    int[] tally = counts.computeIfAbsent(ruleId, ignored -> new int[2]);
                    tally[0]++;
                    if (light.getValue().drawnInFrame(terrainFrame)) tally[1]++;
                }
            }
        }
        List<LightRuleStats> stats = new ArrayList<>(counts.size());
        for (Map.Entry<String, int[]> tally : counts.entrySet()) {
            stats.add(new LightRuleStats(tally.getKey(), tally.getValue()[0], tally.getValue()[1]));
        }
        stats.sort(Comparator.comparingInt(LightRuleStats::total).reversed());
        return stats;
    }

    public void onChunkUnloaded(int chunkX, int chunkZ) {
        BlockDataQueue.markChunkUnloaded(chunkX, chunkZ);
        chunkUnloadEvents.add(packChunkKey(chunkX, chunkZ));
    }

    private static long packChunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public void updateVisibleChunks(
            double cameraX,
            double cameraY,
            double cameraZ,
            PerformanceTimer timer,
            int perfGen,
            int perfDraw) {
        RemixAPI api = host.remixApi();
        if (!host.hasWorld() || api == null) return;
        try (TerrainProfile.Scope updateScope =
                     TerrainProfile.begin("updateVisibleChunks")) {

            long worldEpoch = host.worldEpoch();
            if (worldEpoch != currentWorldEpoch) {
                if (currentWorldEpoch != Long.MIN_VALUE) {
                    LOGGER.info("World changed, clearing terrain");
                    clear();
                }
                currentWorldEpoch = worldEpoch;
            }

            TerrainMaterialSet materials = host.terrainMaterials();
            if (materials == null || !host.areTerrainMaterialsReady()) return;

            if (cntCap == -1) {
                cntCap     = timer.registerCounter("Chunk.Captures");
                cntLightsCulled = timer.registerCounter("Chunk.LightsCulled");
                cntLightsDrawn = timer.registerCounter("Chunk.LightsDrawn");
                cntLightsBeyondReach = timer.registerCounter("Chunk.LightsBeyondReach");
                cntReachable = timer.registerCounter("Chunk.Reachable");
                cntFloodIncrementalUs = timer.registerCounter("Chunk.FloodIncrementalUs");
                cntWorkerMem = timer.registerCounter("Chunk.WorkerMemKB");
                cntPooledDirectMB = timer.registerCounter("Chunk.PooledDirectMB");
                cntBucketGrows = timer.registerCounter("Chunk.BucketGrows");
                cntBucketGrowKB = timer.registerCounter("Chunk.BucketGrowKB");
                cntPendingBuilds = timer.registerCounter("Chunk.PendingBuilds");
                cntPendingMeshMB = timer.registerCounter("Chunk.PendingMeshMB");
                cntReadyMeshes = timer.registerCounter("Chunk.ReadyMeshes");
                cntMeshRetireQueue = timer.registerCounter("Chunk.MeshRetireQueue");
                cntMeshRetireMB = timer.registerCounter("Chunk.MeshRetireMB");
                cntLightOpsPending = timer.registerCounter("Chunk.LightOpsPending");
                cntLightTasks = timer.registerCounter("Chunk.LightTasks");
                cntKnownSections = timer.registerCounter("Chunk.Sections");
                cntColumns = timer.registerCounter("Chunk.Columns");
                cntPublishedColumns = timer.registerCounter("Chunk.PublishedColumns");
                cntGeometryColumns = timer.registerCounter("Chunk.MeshColumns");
                cntMissingColumns = timer.registerCounter("Chunk.MissingColumns");
                cntMissingSections = timer.registerCounter("Chunk.MissingSections");
                cntRetainedPages = timer.registerCounter("Chunk.RetainedPages");
                cntCaptureQueue = timer.registerCounter("Chunk.CaptureQueue");
                cntCaptureQueueMB = timer.registerCounter("Chunk.CaptureQueueMB");
                cntCaptureBackpressure = timer.registerCounter("Chunk.CaptureBlocked");
                cntCaptureEvicted = timer.registerCounter("Chunk.CaptureEvicted");
                cntLightRebuildsSkipped = timer.registerCounter("Chunk.LightRebuildsSkipped");
                cntNeighbourReflagsDropped = timer.registerCounter("Chunk.NeighbourReflagsDropped");
                cntNeighbourReflagsKept = timer.registerCounter("Chunk.NeighbourReflagsKept");
                cntIncompleteFirstBuilds = timer.registerCounter("Chunk.IncompleteFirstBuilds");
                cntPacedChunks = timer.registerCounter("Chunk.PacedChunks");
                cntPacedBacklog = timer.registerCounter("Chunk.PacedBacklog");
                cntChunkApplyUs = timer.registerCounter("Chunk.ApplyUsPerChunk");
                cntPacedUnloads = timer.registerCounter("Chunk.PacedUnloads");
                cntPacedUnloadBacklog = timer.registerCounter("Chunk.PacedUnloadBacklog");
                cntChunkUnloadUs = timer.registerCounter("Chunk.UnloadUsPerChunk");
                cntSurfaceScansSeeded = timer.registerCounter("Chunk.SurfaceScansSeeded");
                cntPagesInstalled = timer.registerCounter("Chunk.PagesInstalled");
                cntInstallBytes = timer.registerCounter("Chunk.InstallBytes");
                cntInstancesAdded = timer.registerCounter("Chunk.InstancesAdded");
                cntInstancesRemoved = timer.registerCounter("Chunk.InstancesRemoved");
                cntMeshesDestroyed = timer.registerCounter("Chunk.MeshesDestroyed");
                perfBfs      = timer.registerSection("Chunk.BFS");
            }

            timer.begin(perfGen);
            try (TerrainProfile.Scope genScope = TerrainProfile.begin("Chunk.Gen")) {
                terrainFrame++;
                columnPublication.beginFrame(terrainFrame);

                int pcx = (int) Math.floor(cameraX) >> 4;
                int pcz = (int) Math.floor(cameraZ) >> 4;
                terrain.setPlayerPos(pcx, pcz);
                terrain.setPlayerBlockPos(
                        (int) Math.floor(cameraX),
                        (int) Math.floor(cameraY),
                        (int) Math.floor(cameraZ));
                syncLightCullDistance();

                long maintenanceDeadline = System.nanoTime() + MAINTENANCE_TIME_BUDGET_NS;
                drainColumnUnloads(maintenanceDeadline);
                drainSectionRemovals(maintenanceDeadline);
                lightReconciler.drain(System.nanoTime() + LIGHT_TIME_BUDGET_NS);
                int capturesProcessed = drainBlockData();
                timer.count(cntCap, capturesProcessed);
                genScope.captureCount(capturesProcessed);
                timer.count(cntWorkerMem, DirectQuadWriter.getTotalAllocatedBytes() / 1024);
                // 保留的区段网格存放在缓冲池中，此处记录的是
                // 垃圾回收器不再统计的堆外内存占用。
                timer.count(cntPooledDirectMB, DirectBufferPool.allocatedBytes() / (1024 * 1024));
                timer.count(cntBucketGrows, DirectQuadWriter.drainGrowthEvents());
                timer.count(cntBucketGrowKB, DirectQuadWriter.drainGrowthCopiedBytes() / 1024);
                timer.count(cntPendingBuilds, columnPublication.pendingBuilds());
                timer.count(cntPendingMeshMB, columnPublication.pendingMeshBytes() / (1024 * 1024));
                timer.count(cntReadyMeshes, columnPublication.readyMeshes());
                timer.count(cntMeshRetireQueue, columnPublication.pendingRetirements());
                timer.count(cntMeshRetireMB, columnPublication.pendingRetirementBytes() / (1024 * 1024));
                timer.count(cntLightOpsPending, lightReconciler.pendingOps());
                timer.count(cntLightTasks, lightReconciler.taskCount());
                timer.count(cntCaptureQueue, BlockDataQueue.pendingCount());
                timer.count(cntCaptureQueueMB, BlockDataQueue.pendingBytes() / (1024 * 1024));
                timer.count(cntCaptureBackpressure, BlockDataQueue.drainBackpressureWaits());
                timer.count(cntCaptureEvicted, BlockDataQueue.drainBackpressureEvictions());
                reflagEvictedSections();
                timer.count(cntLightRebuildsSkipped, SkippedSectionRebuilds.drainLightOnly());
                timer.count(cntNeighbourReflagsDropped, SkippedSectionRebuilds.drainNeighbourInSnapshot());
                timer.count(cntNeighbourReflagsKept, NeighbourReflagFilter.drainKept());
                timer.count(cntIncompleteFirstBuilds, NeighbourReflagFilter.drainIncompleteFirstBuilds());
                timer.count(cntPacedChunks, LocalChunkBatchPacing.drainPacedChunks());
                timer.count(cntPacedBacklog, LocalChunkBatchPacing.pacedBacklog());
                timer.count(cntChunkApplyUs, LocalChunkBatchPacing.applyMicrosPerChunk());
                timer.count(cntPacedUnloads, LocalChunkBatchPacing.drainPacedUnloads());
                timer.count(cntPacedUnloadBacklog, LocalChunkBatchPacing.pacedUnloadBacklog());
                timer.count(cntChunkUnloadUs, LocalChunkBatchPacing.unloadMicrosPerChunk());
                timer.count(cntSurfaceScansSeeded, SkyLightSurfaceScanPolicy.drainSeeded());

                advanceZombieAudit(maintenanceDeadline);
                columnPublication.submitDirtyBuilds(materials, pcx, pcz);

                try (TerrainProfile.Scope installScope =
                             TerrainProfile.begin("installReadyMeshes")) {
                    columnPublication.installReadyMeshes(api);
                }

                publishTerrainDiagnostics();
                TerrainDiagnostics diag = lastTerrainDiagnostics;
                timer.count(cntKnownSections, diag.knownSections());
                timer.count(cntColumns, diag.columns());
                timer.count(cntPublishedColumns, diag.columnsPublished());
                timer.count(cntGeometryColumns, diag.columnsWithGeometry());
                timer.count(cntMissingColumns, diag.columnsMissingGeometry());
                timer.count(cntMissingSections, diag.missingGeometrySections());
                timer.count(cntRetainedPages, diag.retainedPages());

                columnPublication.drainRetirements();

                TerrainNativeCallStats publicationCalls = columnPublication.nativeCallStats();
                timer.count(cntPagesInstalled, publicationCalls.pagesInstalled());
                timer.count(cntInstallBytes, publicationCalls.installBytes());
                timer.count(cntInstancesAdded, publicationCalls.instancesAdded());
                timer.count(cntInstancesRemoved, publicationCalls.instancesRemoved());
                timer.count(cntMeshesDestroyed, publicationCalls.meshesDestroyed());
            } finally {
                timer.end(perfGen);
            }

            timer.begin(perfDraw);
            try (TerrainProfile.Scope drawScope = TerrainProfile.begin("Chunk.Draw")) {
                drawScope.drawCalls(draw(
                        api, timer, cameraX, cameraY, cameraZ));
            } finally {
                timer.end(perfDraw);
            }
        }
    }
    // ── 消费事件 ──

    private void drainColumnUnloads(long deadline) {
        Long key;
        while ((key = chunkUnloadEvents.poll()) != null) {
            // 接收事件时立即取消光源任务，不能等到条目进入
            // 本帧的验证窗口。高速飞行造成的大量卸载事件积压时，
            // 条目可能等待数分钟。若保留光源操作，
            // 光源队列的压力会在这段时间内阻塞整条管线。
            // 从此集合移除的列无需再次取消任务。
            // 只有仍已加载的区块才会创建任务，且 drainBlockData
            // 会在创建前从 pendingColumnUnloads 移除该列。
            // 未收到事件就消失的列，
            // 由失效列巡检负责取消任务。
            if (pendingColumnUnloads.add(key)) {
                cancelLightTasksForColumn((int) (key >> 32), (int) (long) key);
            }
        }
        int removed = 0;
        int examined = 0;
        int unloadBudget = columnUnloadBudget();
        Iterator<Long> iterator = pendingColumnUnloads.iterator();
        while (iterator.hasNext() && examined < MAX_COLUMN_UNLOAD_VALIDATIONS_PER_FRAME) {
            if (examined > 0 && System.nanoTime() >= deadline) return;
            long chunkKey = iterator.next();
            examined++;

            int cx = (int) (chunkKey >> 32);
            int cz = (int) chunkKey;
            if (host.isChunkLoaded(cx, cz)) {
                iterator.remove();
                continue;
            }
            if (columnPublication.retirementBackpressured()
                    || removed >= unloadBudget) {
                continue;
            }

            iterator.remove();
            removeColumnDeferred(cx, cz);
            removed++;
        }
    }

    /**
     * 本帧允许移除的列数。配置值决定稳定状态的处理速度，始终保留这部分额度。
     * 积压每增加 64 列，预算增加一列，增加量最多为验证窗口的一半，避免高速飞行产生的卸载速度超过增量处理能力，
     * 留下数千列只能依赖失效列巡检清理。
     */
    private int columnUnloadBudget() {
        return MAX_COLUMN_UNLOADS_PER_FRAME + Math.min(
                MAX_COLUMN_UNLOAD_VALIDATIONS_PER_FRAME / 2, pendingColumnUnloads.size() / 64);
    }

    /**
     * 重新标记因队列压力丢弃捕获结果的区段，让原版再次重建并触发捕获。
     */
    private void reflagEvictedSections() {
        evictedSectionScratch.clear();
        BlockDataQueue.drainEvictedSections(evictedSectionScratch, MAX_EVICTED_REFLAGS_PER_FRAME);
        if (evictedSectionScratch.isEmpty()) return;

        for (BlockDataQueue.EvictedSection section : evictedSectionScratch) {
            host.scheduleResidentSectionRebuild(
                    section.x(), section.y(), section.z());
        }
    }

    private void drainSectionRemovals(long deadline) {
        deferredSectionRemovals.clear();
        int removed = 0;
        int examined = 0;
        try {
            while (examined < MAX_SECTION_REMOVAL_VALIDATIONS_PER_FRAME) {
                if (examined > 0 && System.nanoTime() >= deadline) return;
                SectionLeftRenderSetQueue.SectionCoord section =
                        SectionLeftRenderSetQueue.pollEmptyCandidate();
                if (section == null) return;
                examined++;

                if (!isLiveSectionEmpty(section.x(), section.y(), section.z())) continue;
                if (removed >= MAX_SECTION_REMOVALS_PER_FRAME
                        || columnPublication.retirementBackpressured()
                        || lightReconciler.isBackpressured()) {
                    deferredSectionRemovals.add(section);
                    continue;
                }

                removeSectionDeferred(section.x(), section.y(), section.z());
                removed++;
            }
        } finally {
            for (SectionLeftRenderSetQueue.SectionCoord section : deferredSectionRemovals) {
                SectionLeftRenderSetQueue.enqueueEmptyCandidate(section);
            }
            deferredSectionRemovals.clear();
        }
    }

    private boolean isLiveSectionEmpty(int cx, int sy, int cz) {
        if (!host.hasWorld()) {
            return false;
        }
        return host.isSectionEmpty(cx, sy, cz);
    }

    private int drainBlockData() {
        if (pendingCaptureIndex >= pending.size()) {
            pending.clear();
            pendingCaptureIndex = 0;
            // 几何处理不能等待光源记录更新。满载的捕获队列会
            // 阻塞原版共享区块工作线程。若这里还要等待光源队列腾出空间，
            // 整条构建管线都会冻结。光源工作继续按独立的逐帧预算推进，
            // 允许稍晚于几何更新。
            BlockDataQueue.drain(pending);
        }

        int skipped = 0;
        int processed = 0;

        while (pendingCaptureIndex < pending.size()) {
            BlockDataQueue.QueuedCapture queued = pending.get(pendingCaptureIndex++);
            processed++;
            TerrainSectionData cap = (TerrainSectionData) queued.data();
            if (!BlockDataQueue.isCurrent(queued)) {
                skipped++;
                releaseMeshData(cap);
                continue;
            }
            int cx = cap.sectionX();
            int sy = cap.sectionY();
            int cz = cap.sectionZ();

            long chunkKey = packChunkKey(cx, cz);
            if (!host.isChunkLoaded(cx, cz)) {
                skipped++;
                releaseMeshData(cap);
                continue;
            }
            if (pendingColumnUnloads.remove(chunkKey)) {
                // 新的有效捕获会取代因原生网格回收压力
                // 而推迟处理的卸载事件。
                LOGGER.debug("Cancelled deferred unload for reloaded chunk ({},{})", cx, cz);
            }

            ColumnPublicationOrchestrator.SectionUpdate update =
                    columnPublication.applySection(cap);
            TerrainState.SectionEntry newEntry = update.current();
            if (newEntry == null) continue;
            TerrainState.SectionEntry oldEntry = update.previous();
            lightReconciler.reconcile(
                    cx, sy, cz, oldEntry, newEntry, cap.lights());
        }

        if (pendingCaptureIndex >= pending.size()) {
            pending.clear();
            pendingCaptureIndex = 0;
        }

        if (skipped > 0 && LOGGER.isDebugEnabled()) {
            LOGGER.debug("Skipped {} stale BlockDataQueue entries for unloaded chunks", skipped);
        }
        return processed;
    }

    /**
     * 在世界区段高度范围内按键查询，避免扫描全部活动光源任务。每列需 O(世界高度) 次映射查找，
     * 只对实际取消的每项任务在线性工作队列中移除一次。每个卸载事件调用一次，单帧可能接收整条边界的卸载事件。
     */
    private void cancelLightTasksForColumn(int cx, int cz) {
        int topSection = host.topSectionCoord();
        for (int sy = host.bottomSectionCoord(); sy < topSection; sy++) {
            lightReconciler.cancel(cx, sy, cz);
        }
    }

    private void removeSectionDeferred(int cx, int sy, int cz) {
        TerrainState.SectionEntry oldEntry = terrain.findSection(cx, sy, cz);
        int changedMask = ColumnPublicationOrchestrator.categoryDifferenceMask(
                oldEntry != null ? oldEntry.data : null, null);
        lightReconciler.cancel(cx, sy, cz);
        lightReconciler.retire(terrain.removeSectionForRetirement(cx, sy, cz));
        if (terrain.findColumn(cx, cz) == null) {
            columnPublication.removeColumn(cx, cz);
        } else if (changedMask != 0) {
            columnPublication.markColumnDirty(cx, cz, changedMask, true);
        }
    }

    private void removeColumnDeferred(int cx, int cz) {
        lightReconciler.retire(terrain.removeColumnForRetirement(cx, cz));
        columnPublication.removeColumn(cx, cz);
    }

    /** 释放确定不会交给地形条目的捕获网格数据。 */
    private static void releaseMeshData(TerrainSectionData capture) {
        SectionMeshData data = capture.meshData();
        if (data != null) data.release();
    }

    /**
     * 重新统计地形指标需要遍历全部区块列两次。这些指标反映缓慢变化的流式加载状态，因此定期刷新，中间沿用已有值。
     * 调用方仍须每帧输出当前值，因为计时器会在每帧开始时清零计数器。
     */
    private void publishTerrainDiagnostics() {
        ColumnPublicationOrchestrator.Diagnostics publication =
                columnPublication.diagnostics(BlockDataQueue.pendingCount());
        lastTerrainDiagnostics = new TerrainDiagnostics(
                terrain.columnCount(), publication.columnsPublished(),
                publication.columnsWithGeometry(), publication.columnsMissingGeometry(),
                publication.missingGeometrySections(), publication.retainedPages(),
                terrain.sectionCount(), publication.pendingBuilds(),
                publication.readyMeshes(), publication.captureQueue(),
                publication.pendingMeshBytes());
    }

    /** @return 本轮提交的原生实例数量 */
    private int draw(
            RemixAPI api,
            PerformanceTimer t,
            double cameraX,
            double cameraY,
            double cameraZ) {
        t.begin(perfBfs);
        try (TerrainProfile.Scope bfsScope =
                     TerrainProfile.begin("BFS reachability")) {
            terrain.ensureReachabilityOnce();
        }
        t.end(perfBfs);

        int drawCalls = 0;
        int lightsCulled = 0;
        int lightsDrawn = 0;
        int lightsBeyondReach = 0;

        try (TerrainProfile.Scope traversalScope =
                     TerrainProfile.begin("draw traversal")) {
            // Remix 会保留场景中的实例直到显式移除，每个地形实例已在创建或修改时提交。
            // 逐帧重复提交全部实例只会重申运行时已持有的状态。
            // 唯一需要重新提交的情况是恢复先前隐藏的实例。
            // hideRetainedInstances() 会移除所有实例，
            // 在重新提交前这些句柄均处于未激活状态。
            drawCalls += columnPublication.resubmitHiddenInstances(api);

            for (TerrainState.ChunkColumn column : terrain.columns()) {
                if (!terrain.isColumnWithinLightCullRange(column.cx, column.cz)) {
                    lightsCulled += column.lightCount();
                    continue;
                }
                List<TerrainState.SectionEntry> sections = column.sectionEntries();
                for (int sectionIndex = 0; sectionIndex < sections.size(); sectionIndex++) {
                    TerrainState.SectionEntry entry = sections.get(sectionIndex);
                    if (!terrain.isSectionReachableForLights(column.cx, column.cz, entry.sy)) {
                        lightsCulled += entry.lightCount();
                        continue;
                    }
                    List<TerrainLight> lights = entry.lightEntries();
                    for (int lightIndex = 0; lightIndex < lights.size(); lightIndex++) {
                        TerrainLight light = lights.get(lightIndex);
                        if (light.shouldDraw(
                                cameraX,
                                cameraY,
                                cameraZ,
                                lightReachThreshold,
                                terrainFrame)) {
                            light.light.drawFast(api);
                            lightsDrawn++;
                        } else {
                            lightsBeyondReach++;
                        }
                    }
                }
            }
            traversalScope.drawCalls(drawCalls);
        }

        t.count(cntLightsCulled, lightsCulled);
        t.count(cntLightsDrawn, lightsDrawn);
        t.count(cntLightsBeyondReach, lightsBeyondReach);
        t.count(cntReachable, terrain.reachableCount());
        t.count(cntFloodIncrementalUs, terrain.takeIncrementalFloodNanos() / 1_000L);
        return drawCalls;
    }

    /** 隐藏保留的地形实例，同时保留缓存的网格。 */
    public void hideRetainedInstances() {
        columnPublication.hideRetainedInstances(host.remixApi());
    }

    /** 将安全巡检分散到多帧，避免单帧开销随视距增大。 */
    private void advanceZombieAudit(long deadline) {
        if (!host.hasWorld()) return;
        if (columnPublication.retirementBackpressured()
                || lightReconciler.isBackpressured()) return;

        if (zombieAuditColumns == null) {
            if (++framesSinceAudit < ZOMBIE_AUDIT_INTERVAL) return;
            framesSinceAudit = 0;
            zombieAuditColumns = terrain.columnKeysSnapshot();
            zombieAuditCursor = 0;
            zombieAuditRemoved = 0;
        }

        int end = Math.min(zombieAuditColumns.length,
                zombieAuditCursor + ZOMBIE_AUDIT_COLUMNS_PER_FRAME);
        int examined = 0;
        int removedThisFrame = 0;
        while (zombieAuditCursor < end) {
            if (examined > 0 && System.nanoTime() >= deadline) return;
            long key = zombieAuditColumns[zombieAuditCursor++];
            examined++;
            int cx = (int) (key >> 32);
            int cz = (int) key;
            if (!host.isChunkLoaded(cx, cz)
                    && terrain.findColumn(cx, cz) != null) {
                // 该列离开时没有产生卸载事件，
                // 因此还没有取消它的光源任务。
                cancelLightTasksForColumn(cx, cz);
                removeColumnDeferred(cx, cz);
                zombieAuditRemoved++;
                if (++removedThisFrame >= ZOMBIE_AUDIT_REMOVALS_PER_FRAME) return;
            }
        }

        if (zombieAuditCursor == zombieAuditColumns.length) {
            if (zombieAuditRemoved > 0) {
                LOGGER.warn("Zombie audit: removed {} orphaned columns", zombieAuditRemoved);
            }
            zombieAuditColumns = null;
        }
    }

    public void clear() {
        columnPublication.clear();
        lightReconciler.retire(terrain.clearForRetirement());
        lightReconciler.clear();
        currentWorldEpoch = Long.MIN_VALUE;
        for (int i = pendingCaptureIndex; i < pending.size(); i++) {
            pending.get(i).data().release();
        }
        pending.clear();
        pendingCaptureIndex = 0;
        BlockDataQueue.clear();
        SectionLeftRenderSetQueue.clear();
        chunkUnloadEvents.clear();
        pendingColumnUnloads.clear();
        framesSinceAudit = 0;
        terrainFrame = 0;
        zombieAuditColumns = null;
        zombieAuditCursor = 0;
        zombieAuditRemoved = 0;
        lastTerrainDiagnostics = TerrainDiagnostics.EMPTY;
        // 下一帧重新计算指标，避免继续使用已清零的值。
        LOGGER.info("ChunkManager cleared");
    }

    public void destroy() {
        clear();
        columnPublication.shutdown();
    }

    /**
     * 共享地形驱动使用的版本专属 Minecraft 访问接口。实现只负责转换宿主状态，地形策略由这里统一决定。
     */
    public interface Host {
        RemixAPI remixApi();
        TerrainMaterialSet terrainMaterials();
        boolean areTerrainMaterialsReady();
        boolean hasWorld();
        long worldEpoch();
        int viewDistanceChunks();
        boolean isChunkLoaded(int chunkX, int chunkZ);
        boolean isSectionEmpty(int chunkX, int sectionY, int chunkZ);
        int bottomSectionCoord();
        int topSectionCoord();
        void scheduleResidentSectionRebuild(int sectionX, int sectionY, int sectionZ);
        TerrainLightReconciler.Radiance resolveRadiance(LightEntry entry);
        float torchReferencePower();
    }

}
