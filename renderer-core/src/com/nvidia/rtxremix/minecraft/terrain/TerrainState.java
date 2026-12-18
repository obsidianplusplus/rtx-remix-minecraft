/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.core.terrain.TerrainSectionSnapshot;
import com.nvidia.rtxremix.minecraft.util.LongObjectMap;
import com.nvidia.rtxremix.minecraft.util.LongIntMap;
import com.nvidia.rtxremix.minecraft.util.LongHashSet;
import com.nvidia.rtxremix.minecraft.util.IntObjectMap;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionMeshData;
import com.nvidia.rtxremix.minecraft.asset.RemixLight;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 按区块列索引地形数据和方块光源的连通状态。网格和保留场景的所有权归 {@code ChunkManager} 管理，
 * 相机移动不会在此类中改变几何资源的所有权。
 *
 * <p>区段数据有明确的所有者。{@link #addSection} 接管调用方传入的引用，条目被替换、移除、清空或因重复而拒收时由此处释放。
 * 列构建任务在其他线程读取数据期间持有自己的引用。
 */
public class TerrainState {

    /** 同一固定区块列坐标下的全部已捕获区段。 */
    public static final class ChunkColumn {
        public final int cx, cz;
        private final IntObjectMap<SectionEntry> sections = new IntObjectMap<>();
        private final List<SectionEntry> sectionEntries = new ArrayList<>();
        private int lightCount;

        ChunkColumn(int cx, int cz) { this.cx = cx; this.cz = cz; }

        public SectionEntry section(int sy) {
            return sections.get(sy);
        }

        public List<SectionEntry> sectionEntries() {
            return sectionEntries;
        }

        public boolean isEmpty() {
            return sectionEntries.isEmpty();
        }

        public int sectionCount() {
            return sectionEntries.size();
        }

        SectionEntry putSection(int sy, SectionEntry entry) {
            SectionEntry previous = sections.put(sy, entry);
            if (previous == null) {
                sectionEntries.add(entry);
            } else {
                int index = sectionEntries.indexOf(previous);
                if (index >= 0) {
                    sectionEntries.set(index, entry);
                } else {
                    sectionEntries.add(entry);
                }
                releaseData(previous.data);
            }
            return previous;
        }

        SectionEntry removeSection(int sy) {
            SectionEntry removed = sections.remove(sy);
            if (removed != null) {
                sectionEntries.remove(removed);
                releaseData(removed.data);
            }
            return removed;
        }

        List<RemixLight> detachSectionLights() {
            List<RemixLight> detached = new ArrayList<>(Math.max(0, lightCount));
            for (int i = 0, count = sectionEntries.size(); i < count; i++) {
                for (TerrainLight record : sectionEntries.get(i).lightEntries) {
                    detached.add(record.light);
                }
            }
            clearSections();
            return detached;
        }

        void clearSections() {
            for (int i = 0, count = sectionEntries.size(); i < count; i++) {
                SectionEntry entry = sectionEntries.get(i);
                entry.clearLightOwnership();
                releaseData(entry.data);
            }
            sections.clear();
            sectionEntries.clear();
            lightCount = 0;
        }

        public int lightCount() { return lightCount; }
    }

    /** 存储的区段数据，包括去重哈希、世界偏移和供网格构建使用的不透明数据对象。 */
    public static final class SectionEntry {
        public final int sy;
        public final int dataHash;
        public final int xOff, yOff, zOff;
        public final Object data;
        /**
         * 区段六个面的开放情况分别用 64 位掩码表示。每面按 8×8 划分，每个子区域含 2×2 个方块。
         * 子区域 {@code i} 至少有一个非完全不透明的方块时置位第 {@code i} 位。掩码为 0 表示整面封闭。
         */
        public final long topFaceMask, bottomFaceMask;
        public final long eastFaceMask, westFaceMask;
        public final long southFaceMask, northFaceMask;
        /**
         * 以 64 个 long 紧凑保存 16×16×16 区域内的不透明信息。方块是完整不透明立方体时将索引 {@code (y*256 + z*16 + x)} 对应位置 1。
         * 从玩家位置启动三维连通性广度优先搜索（BFS）时，用于区段内洪泛。测试可传入 {@code null}，区段之间的开放关系仍由面掩码定义。
         */
        public final long[] opacityBitmap;
        private final Map<BlockLightKey, TerrainLight> lights = new HashMap<>();
        private final List<TerrainLight> lightEntries = new ArrayList<>();
        /**
         * 每个光源的参数指纹，供重建时比较差异。两次捕获具有相同的键和指纹时，会生成完全相同的 {@link com.nvidia.rtxremix.LightInfo}，
         * 因此可将原有的 {@link RemixLight} 转移至替换区段，无需往返调用原生更新接口。
         */
        private final Map<BlockLightKey, Integer> lightFingerprints = new HashMap<>();

        public SectionEntry(int hash, int xOff, int yOff, int zOff, Object data,
                            long topFaceMask, long bottomFaceMask,
                             long eastFaceMask, long westFaceMask,
                             long southFaceMask, long northFaceMask,
                             long[] opacityBitmap) {
            this.sy = yOff >> 4;
            this.dataHash = hash;
            this.xOff = xOff;
            this.yOff = yOff;
            this.zOff = zOff;
            this.data = data;
            this.topFaceMask = topFaceMask;
            this.bottomFaceMask = bottomFaceMask;
            this.eastFaceMask = eastFaceMask;
            this.westFaceMask = westFaceMask;
            this.southFaceMask = southFaceMask;
            this.northFaceMask = northFaceMask;
            this.opacityBitmap = opacityBitmap;
        }

        public Map<BlockLightKey, TerrainLight> lights() { return lights; }
        public List<TerrainLight> lightEntries() { return lightEntries; }
        public int lightCount() { return lightEntries.size(); }
        public Map<BlockLightKey, Integer> lightFingerprints() { return lightFingerprints; }

        public void putLight(BlockLightKey key, TerrainLight light) {
            TerrainLight previous = lights.put(key, light);
            if (previous == null) {
                lightEntries.add(light);
            } else {
                int index = lightEntries.indexOf(previous);
                if (index >= 0) {
                    lightEntries.set(index, light);
                } else {
                    lightEntries.add(light);
                }
            }
        }

        /** 从所有者移除单个光源，保留其原生资源。 */
        public TerrainLight removeLight(BlockLightKey key) {
            TerrainLight removed = lights.remove(key);
            if (removed != null) lightEntries.remove(removed);
            lightFingerprints.remove(key);
            return removed;
        }

        /** 分离全部光源，由调用方分批回收。 */
        public List<RemixLight> detachLights() {
            List<RemixLight> detached = new ArrayList<>(lightEntries.size());
            for (TerrainLight record : lightEntries) detached.add(record.light);
            clearLightOwnership();
            return detached;
        }

        private void clearLightOwnership() {
            lights.clear();
            lightEntries.clear();
            lightFingerprints.clear();
        }

    }

    /** 释放所有者持有的区段数据引用。测试夹具传入普通对象。 */
    private static void releaseData(Object data) {
        if (data instanceof SectionMeshData) {
            ((SectionMeshData) data).release();
        }
    }
    private int playerCx = Integer.MIN_VALUE;
    private int playerCz = Integer.MIN_VALUE;
    private int playerSy = Integer.MIN_VALUE;
    private final LongObjectMap<ChunkColumn> columnMap = new LongObjectMap<>();

    /** 最小光源剔除半径为一个区块，与列检查的粒度一致。 */
    public static final int MIN_LIGHT_CULL_BLOCKS = 16;

    public TerrainState(int lightCullBlocks) {
        this(lightCullBlocks, DEFAULT_FLOOD_SLICE_NANOS, DEFAULT_RECOMPUTE_COOLDOWN_NANOS);
    }

    /**
     * @param lightCullBlocks 初始半径，以方块计。低于 {@link #MIN_LIGHT_CULL_BLOCKS} 时取该下限
     * @param floodSliceNanos 渲染线程每帧用于重建的时间预算
     * @param recomputeCooldownNanos 两次重建开始时间的最小间隔
     */
    public TerrainState(int lightCullBlocks, long floodSliceNanos, long recomputeCooldownNanos) {
        this.lightCullBlocks = Math.max(MIN_LIGHT_CULL_BLOCKS, lightCullBlocks);
        this.floodSliceNanos = floodSliceNanos;
        this.recomputeCooldownNanos = recomputeCooldownNanos;
        updateFloodRadius();
    }

    // ── 访问方法 ──

    public int columnCount() { return columnMap.size(); }
    public int sectionCount() {
        int count = 0;
        for (ChunkColumn column : columnMap.values()) count += column.sectionCount();
        return count;
    }
    public Iterable<ChunkColumn> columns() { return columnMap.values(); }

    public ChunkColumn findColumn(int cx, int cz) {
        return columnMap.get(packKey(cx, cz));
    }

    /** 使用基本类型的快照，供工作量有限的维护扫描使用。 */
    public long[] columnKeysSnapshot() {
        long[] out = new long[columnMap.size()];
        int index = 0;
        for (ChunkColumn col : columnMap.values()) {
            out[index++] = packKey(col.cx, col.cz);
        }
        return index == out.length ? out : Arrays.copyOf(out, index);
    }

    // ── 添加区段 ──

    /**
     * 添加或更新 (cx, sy, cz) 处的区段，必要时创建所在列。
     * @return 新增或替换区段时返回新建的 {@link SectionEntry}。调用方应通过 {@link #getReplacedEntry} 取得旧条目并比较光源。
     *         哈希去重判定无变化时返回 {@code null}
     */
    public SectionEntry addSection(int cx, int sy, int cz, int dataHash, Object data) {
        return addSection(cx, sy, cz, dataHash, data,
                -1L, -1L, -1L, -1L, -1L, -1L, null);
    }

    /**
     * 添加或更新带逐面开放掩码的区段，供垂直和水平两个方向上的三维子区域连通性剔除使用。
     */
    public SectionEntry addSection(int cx, int sy, int cz, int dataHash, Object data,
                                    long topFaceMask, long bottomFaceMask,
                                    long eastFaceMask, long westFaceMask,
                                    long southFaceMask, long northFaceMask,
                                    long[] opacityBitmap) {
        ChunkColumn col = getOrCreateColumn(cx, cz);

        SectionEntry existing = col.section(sy);
        if (existing != null && existing.dataHash == dataHash) {
            releaseData(data);
            return null;
        }

        SectionEntry newEntry = new SectionEntry(dataHash, cx * 16, sy * 16, cz * 16, data,
                                                   topFaceMask, bottomFaceMask,
                                                  eastFaceMask, westFaceMask,
                                                  southFaceMask, northFaceMask,
                                                  opacityBitmap);
        lastReplacedEntry = col.putSection(sy, newEntry);

        // 增量更新可达性。
        // 若密封状态的改变可能切断区段之间的连接，标记为需要重建。
        // 否则先尝试用开销较小的局部洪泛扩展可达范围。
        if (cx == playerCx && cz == playerCz && sy == playerSy) {
            // 添加或更新玩家所在区段时始终重新计算，
            // 使受限洪泛使用最新的不透明位图。
            reachabilityDirty = true;
        } else if (reachabilityIncomplete && !cachedSeedFacesValid) {
            // 起点本身缺失时必须重建。孤立平台已有真实起点，可以增量接入相邻区段。
            reachabilityDirty = true;
        } else if (existing != null && (
                (existing.topFaceMask & ~topFaceMask) != 0 ||
                (existing.bottomFaceMask & ~bottomFaceMask) != 0 ||
                (existing.eastFaceMask & ~eastFaceMask) != 0 ||
                (existing.westFaceMask & ~westFaceMask) != 0 ||
                (existing.southFaceMask & ~southFaceMask) != 0 ||
                (existing.northFaceMask & ~northFaceMask) != 0)) {
            // 此前开放的子区域已封闭，可能导致连通性中断。
            reachabilityDirty = true;
        } else if (!reachabilityDirty) {
            expandReachability(cx, cz, sy);
        }

        return newEntry;
    }

    private SectionEntry lastReplacedEntry;

    /**
     * 返回上次 {@link #addSection} 替换下来的旧条目。若是新增区段则为 {@code null}。仅在 {@code addSection} 返回非空后立即读取才有效。
     */
    public SectionEntry getReplacedEntry() { return lastReplacedEntry; }

    /** 只有 {@code entry} 仍是当前坐标的有效所有者时才为真。 */
    public boolean isCurrentSectionEntry(int cx, int sy, int cz, SectionEntry entry) {
        ChunkColumn col = columnMap.get(packKey(cx, cz));
        return col != null && col.section(sy) == entry;
    }

    /** 返回当前坐标的区段所有者，若不存在则返回 {@code null}。 */
    public SectionEntry findSection(int cx, int sy, int cz) {
        ChunkColumn col = columnMap.get(packKey(cx, cz));
        return col != null ? col.section(sy) : null;
    }

    /** 仅对当前这一代区段应用已提交的光源数量变化。 */
    public boolean adjustSectionLightCount(int cx, int sy, int cz,
                                           SectionEntry entry, int delta) {
        if (delta == 0) return true;
        ChunkColumn col = columnMap.get(packKey(cx, cz));
        if (col == null || col.section(sy) != entry) return false;
        col.lightCount = Math.max(0, col.lightCount + delta);
        return true;
    }

    /** 移除区段并将其原生光源移交给调用方。 */
    public List<RemixLight> removeSectionForRetirement(int cx, int sy, int cz) {
        ChunkColumn col = columnMap.get(packKey(cx, cz));
        if (col == null) return Collections.emptyList();

        SectionEntry removed = col.section(sy);
        List<RemixLight> retired = Collections.emptyList();
        if (removed != null) {
            int removedLights = removed.lightCount();
            retired = removed.detachLights();
            col.removeSection(sy);
            col.lightCount -= removedLights;
            reachabilityDirty = true;  // 移除区段可能切断连通路径。
        }
        if (col.isEmpty()) removeColumnForRetirement(cx, cz);
        return retired;
    }

    /** 移除区块列并将其原生光源移交给调用方。 */
    public List<RemixLight> removeColumnForRetirement(int cx, int cz) {
        long key = packKey(cx, cz);
        ChunkColumn col = columnMap.get(key);
        if (col == null) return Collections.emptyList();

        List<RemixLight> retired = col.detachSectionLights();
        columnMap.remove(key);
        reachabilityDirty = true;  // 移除区块列可能切断连通路径。
        return retired;
    }

    // ── 玩家位置 ──

    public void setPlayerPos(int cx, int cz) {
        playerCx = cx;
        playerCz = cz;
    }

    /** 玩家在世界中的精确方块坐标，供区段内洪泛使用。 */
    private int playerBlockX = Integer.MIN_VALUE;
    private int playerBlockY = Integer.MIN_VALUE;
    private int playerBlockZ = Integer.MIN_VALUE;
    private SectionEntry cachedSeedSection;
    private final long[] cachedSeedFaces = new long[6];
    private boolean cachedSeedFacesValid;

    /**
     * 设置玩家所在的精确方块位置，推导区段 Y 坐标。当玩家进入另一个边长为 2 的子区域时，标记可达性需要更新。此粒度与面掩码一致。
     */
    public void setPlayerBlockPos(int bx, int by, int bz) {
        // 仅在玩家跨过边长为 2 的子区域边界时重新判断。
        if ((bx >> 1) == (playerBlockX >> 1) &&
            (by >> 1) == (playerBlockY >> 1) &&
            (bz >> 1) == (playerBlockZ >> 1)) {
            playerBlockX = bx; playerBlockY = by; playerBlockZ = bz;
            return;
        }

        boolean sectionChanged = playerBlockX == Integer.MIN_VALUE
                || (bx >> 4) != (playerBlockX >> 4)
                || (by >> 4) != (playerBlockY >> 4)
                || (bz >> 4) != (playerBlockZ >> 4);
        playerBlockX = bx;
        playerBlockY = by;
        playerBlockZ = bz;
        playerSy = by >> 4;

        if (sectionChanged) {
            cachedSeedFacesValid = false;
            reachabilityDirty = true;
            return;
        }
        if (reachabilityDirty || hasSameSeedConnectivity()) {
            return;
        }
        reachabilityDirty = true;
    }

    /** 移动后仍在同一局部连通分量且玩家所在区段的可达出口不变时为真。 */
    private boolean hasSameSeedConnectivity() {
        if (!cachedSeedFacesValid) return false;
        ChunkColumn column = columnMap.get(packKey(playerCx, playerCz));
        SectionEntry section = column != null ? column.section(playerSy) : null;
        if (section == null || section != cachedSeedSection || section.opacityBitmap == null) {
            return false;
        }
        long[] faces = localFloodFill(section.opacityBitmap,
                playerBlockX & 15, playerBlockY & 15, playerBlockZ & 15);
        return Arrays.equals(cachedSeedFaces, faces);
    }

    /** 为单列区块创建顺序确定的区段快照。 */
    public List<TerrainSectionSnapshot> createSnapshot(ChunkColumn column) {
        List<SectionEntry> entries = new ArrayList<>(column.sectionEntries());
        entries.sort(Comparator.comparingInt(entry -> entry.sy));
        List<TerrainSectionSnapshot> out = new ArrayList<>(entries.size());
        for (SectionEntry entry : entries) {
            if (entry.data != null) {
                out.add(new TerrainSectionSnapshot(
                        entry.xOff, entry.yOff, entry.zOff, entry.data));
            }
        }
        return out;
    }

    /** 光源剔除距离，以方块为单位。XZ 平面使用切比雪夫距离，Y 方向结合 BFS。距离不会小于 {@link #MIN_LIGHT_CULL_BLOCKS}。 */
    private int lightCullBlocks;

    /**
     * 可达性洪泛允许覆盖的盒状区域半径，单位为区块，等于 lightCullBlocks 右移 4 位。
     *
     * <p>这里限制的是<i>空间范围</i>，不是路径长度。剔除查询均使用区块切比雪夫距离，洪泛也必须能到达同一盒子的角落。
     * 若限制 BFS 步数，则只能覆盖内接菱形（{@code |dx| + |dz| <= radius}），盒内其余区域会被误剔除，最坏时对角线方向只有剔除半径的 0.707 倍。
     */
    private int floodRadiusChunks;

    // ── 洪泛调度 ──
    /** 完整洪泛重建中，渲染线程每个时间片可用的预算。 */
    private static final long DEFAULT_FLOOD_SLICE_NANOS =
            Long.getLong("rtxremix.light.floodSliceNs", 500_000L);
    /**
     * 两次重建的最小间隔。旧结果沿用几帧通常难以察觉，因为 XZ 切比雪夫距离检查已经避免了明显的突兀剔除，Y 方向的细化也只是近似。
     */
    private static final long DEFAULT_RECOMPUTE_COOLDOWN_NANOS = 200_000_000L;
    /**
     * 每取出指定数量的条目后检查一次截止时间，保证每个时间片都能推进。以掩码代替取模，因此必须为 2 的幂。
     */
    private static final int FLOOD_DEADLINE_CHECK_INTERVAL = 64;

    private final long floodSliceNanos;
    private final long recomputeCooldownNanos;
    /** 上次重建开始时 {@link System#nanoTime()} 的读数。 */
    private long lastRecomputeNanos;
    /** 上次调用 {@link #takeIncrementalFloodNanos()} 后，渲染线程用于增量洪泛的总时间。 */
    private long incrementalFloodNanos;

    // ── 无临时分配的区段级 BFS 队列 ──
    /**
     * 展平的 int 缓冲区，每条记录占四个整数 (cx, cz, sy, dist)。按需增长但不缩小，跨帧复用以降低垃圾回收压力。
     */
    private int[] bfsQBuf = new int[4 * 8192];
    private int bfsQHead, bfsQTail;

    private void bfsQReset() { bfsQHead = bfsQTail = 0; }

    private void bfsQEnqueue(int cx, int cz, int sy, int dist) {
        int i = bfsQTail * 4;
        if (i + 4 > bfsQBuf.length)
            bfsQBuf = Arrays.copyOf(bfsQBuf, bfsQBuf.length * 2);
        bfsQBuf[i] = cx; bfsQBuf[i + 1] = cz; bfsQBuf[i + 2] = sy; bfsQBuf[i + 3] = dist;
        bfsQTail++;
    }

    private void updateFloodRadius() {
        int oldRadius = floodRadiusChunks;
        floodRadiusChunks = lightCullBlocks >> 4;
        if (floodRadiusChunks != oldRadius) reachabilityDirty = true;
    }

    /**
     * 当区段位于玩家周围的洪泛盒内，即三个坐标轴上与玩家的距离均不超过 {@link #floodRadiusChunks} 时为真。
     */
    private boolean withinFloodRadius(int cx, int cz, int sy) {
        if (playerCx == Integer.MIN_VALUE) return true;
        if (Math.abs(cx - playerCx) > floodRadiusChunks) return false;
        if (Math.abs(cz - playerCz) > floodRadiusChunks) return false;
        return playerSy == Integer.MIN_VALUE
                || Math.abs(sy - playerSy) <= floodRadiusChunks;
    }

    /** 运行时设置以方块计的光源剔除距离，不足一个区块时按一个区块处理。 */
    public void setLightCullBlocks(int blocks) {
        this.lightCullBlocks = Math.max(MIN_LIGHT_CULL_BLOCKS, blocks);
        int previousRadius = floodRadiusChunks;
        updateFloodRadius();
        // 正在构建的结果采用旧半径初始化并分帧处理，
        // 若发布将导致两种半径混在同一集合中。丢弃旧结果，
        // 让下次 ensureReachability 按新半径重新初始化。
        if (floodRadiusChunks != previousRadius && floodBuildInFlight) {
            floodBuildInFlight = false;
            bfsQReset();
        }
    }

    public int getLightCullBlocks() { return lightCullBlocks; }

    /**
     * 已发布的可达集合，将区段键 (cx, cz, sy) 映射到该区段距玩家搜索起点的 BFS 距离。查询只读此映射。
     * 重建时跨帧填充 {@link #buildingReachable}，完成后再交换。
     *
     * <p>采用基本类型 long 到 int 的映射。洪泛每次重建需要写入数千条记录，若逐项装箱，这部分开销会占据主导。
     */
    private LongIntMap reachable3D = new LongIntMap();
    /** 至少有一个区段可达的列键，用于起点数据不完整时的回退判断。 */
    private LongHashSet bfsCoveredColumns = new LongHashSet();
    private LongIntMap buildingReachable = new LongIntMap();
    private LongHashSet buildingColumns = new LongHashSet();
    private boolean floodBuildInFlight;
    /** 起点数据缺失，或起点的可达开口只通往未建模的空气。 */
    private boolean buildingIncomplete;

    /** 移除区段、关闭边界或玩家移动时置位，重建开始时清零。 */
    private boolean reachabilityDirty = true;
    /** 每帧由 {@link #ensureReachabilityOnce()} 清除。 */
    private boolean reachabilityEnsured = false;

    /** 已发布的搜索结果是否需要对未覆盖列采用距离判定。 */
    private boolean reachabilityIncomplete = false;

    /**
     * 每帧入口。用一个时间片继续正在进行的重建，或在集合已标记且冷却结束后启动重建。本帧后续的查询无需重复检查重建标记。
     */
    public void ensureReachabilityOnce() {
        reachabilityEnsured = false;
        ensureReachability();
    }

    private void ensureReachability() {
        if (reachabilityEnsured) return;
        reachabilityEnsured = true;
        if (floodBuildInFlight) {
            continueFloodBuild();
            return;
        }
        if (!reachabilityDirty) return;
        long now = System.nanoTime();
        if (!reachable3D.isEmpty() && now - lastRecomputeNanos < recomputeCooldownNanos) {
            return; // 保留重建标记，下一帧重试。
        }
        startFloodBuild(now);
        if (floodBuildInFlight) continueFloodBuild();
    }

    /** 正在跨帧填充重建结果时为真。 */
    public boolean isFloodBuildInFlight() {
        return floodBuildInFlight;
    }

    /** 返回并清零渲染线程从上次调用到现在用于增量洪泛的时间。 */
    public long takeIncrementalFloodNanos() {
        long nanos = incrementalFloodNanos;
        incrementalFloodNanos = 0;
        return nanos;
    }

    /**
     * 从玩家所在区段开始填充构建中的集合。若该区段及不透明数据齐全，仅从局部洪泛能到达的面扩展。
     * 否则从最近的区段开始不受限搜索。若所在列尚未加载，集合保持为空，允许绘制全部内容。
     */
    private void startFloodBuild(long now) {
        reachabilityDirty = false;
        lastRecomputeNanos = now;
        buildingReachable.clear();
        buildingColumns.clear();
        cachedSeedFacesValid = false;
        cachedSeedSection = null;
        bfsQReset();
        floodBuildInFlight = true;
        buildingIncomplete = seedFloodBuild();
        if (bfsQHead == bfsQTail) publishFloodBuild();
    }

    /** 返回起点的连通性信息是否不足。 */
    private boolean seedFloodBuild() {
        if (playerSy == Integer.MIN_VALUE || columnMap.isEmpty()) return true;

        ChunkColumn startCol = columnMap.get(packKey(playerCx, playerCz));
        SectionEntry se = (startCol != null) ? startCol.section(playerSy) : null;

        if (se != null && se.opacityBitmap != null && playerBlockX != Integer.MIN_VALUE) {
            long key = pack3DKey(playerCx, playerCz, playerSy);
            markReachable(buildingReachable, buildingColumns, key, playerCx, playerCz, playerSy, 0);

            int lx = playerBlockX & 15;
            int ly = playerBlockY & 15;
            int lz = playerBlockZ & 15;
            long[] reachableFaces = localFloodFill(se.opacityBitmap, lx, ly, lz);
            System.arraycopy(reachableFaces, 0, cachedSeedFaces, 0, cachedSeedFaces.length);
            cachedSeedSection = se;
            cachedSeedFacesValid = true;
            return seedFromConstrainedFaces(startCol, playerSy, se, reachableFaces);
        }
        if (startCol != null && !startCol.isEmpty()) {
            int seedSy = clampSy(startCol, playerSy);
            long key = pack3DKey(playerCx, playerCz, seedSy);
            markReachable(buildingReachable, buildingColumns, key, playerCx, playerCz, seedSy, 0);
            bfsQEnqueue(playerCx, playerCz, seedSy, 0);
            return true;
        }
        return true;
    }

    private void continueFloodBuild() {
        bfsFlood(buildingReachable, buildingColumns, System.nanoTime() + floodSliceNanos);
        if (bfsQHead == bfsQTail) publishFloodBuild();
    }

    /** 换入已完成的结果，旧的已发布映射用作下次构建的临时空间。 */
    private void publishFloodBuild() {
        LongIntMap finishedMap = buildingReachable;
        buildingReachable = reachable3D;
        reachable3D = finishedMap;
        LongHashSet finishedColumns = buildingColumns;
        buildingColumns = bfsCoveredColumns;
        bfsCoveredColumns = finishedColumns;
        reachabilityIncomplete = buildingIncomplete;
        floodBuildInFlight = false;
        bfsQReset();
    }

    /** 只从玩家实际能抵达的开放面开始搜索。全空气区段没有网格，不能按实心墙处理。 */
    private boolean seedFromConstrainedFaces(ChunkColumn col, int sy,
                                             SectionEntry se, long[] reachableFaces) {
        boolean opensIntoAir = false;
        int cx = col.cx, cz = col.cz;

        // 上 (y+1)
        long effTop = reachableFaces[0] & se.topFaceMask;
        if (effTop != 0) {
            SectionEntry above = col.section(sy + 1);
            opensIntoAir |= above == null;
            if (above != null && (effTop & above.bottomFaceMask) != 0) {
                long k = pack3DKey(cx, cz, sy + 1);
                markReachable(buildingReachable, buildingColumns, k, cx, cz, sy + 1, 1);
                bfsQEnqueue(cx, cz, sy + 1, 1);
            }
        }

        // 下 (y-1)
        long effBottom = reachableFaces[1] & se.bottomFaceMask;
        if (effBottom != 0) {
            SectionEntry below = col.section(sy - 1);
            opensIntoAir |= below == null;
            if (below != null && (effBottom & below.topFaceMask) != 0) {
                long k = pack3DKey(cx, cz, sy - 1);
                markReachable(buildingReachable, buildingColumns, k, cx, cz, sy - 1, 1);
                bfsQEnqueue(cx, cz, sy - 1, 1);
            }
        }

        // 东 (cx+1)
        long effEast = reachableFaces[2] & se.eastFaceMask;
        if (effEast != 0) {
            ChunkColumn ecol = columnMap.get(packKey(cx + 1, cz));
            SectionEntry ese = (ecol != null) ? ecol.section(sy) : null;
            opensIntoAir |= ese == null;
            if (ese != null && (effEast & ese.westFaceMask) != 0) {
                long k = pack3DKey(cx + 1, cz, sy);
                markReachable(buildingReachable, buildingColumns, k, cx + 1, cz, sy, 1);
                bfsQEnqueue(cx + 1, cz, sy, 1);
            }
        }

        // 西 (cx-1)
        long effWest = reachableFaces[3] & se.westFaceMask;
        if (effWest != 0) {
            ChunkColumn wcol = columnMap.get(packKey(cx - 1, cz));
            SectionEntry wse = (wcol != null) ? wcol.section(sy) : null;
            opensIntoAir |= wse == null;
            if (wse != null && (effWest & wse.eastFaceMask) != 0) {
                long k = pack3DKey(cx - 1, cz, sy);
                markReachable(buildingReachable, buildingColumns, k, cx - 1, cz, sy, 1);
                bfsQEnqueue(cx - 1, cz, sy, 1);
            }
        }

        // 南 (cz+1)
        long effSouth = reachableFaces[4] & se.southFaceMask;
        if (effSouth != 0) {
            ChunkColumn scol = columnMap.get(packKey(cx, cz + 1));
            SectionEntry sse = (scol != null) ? scol.section(sy) : null;
            opensIntoAir |= sse == null;
            if (sse != null && (effSouth & sse.northFaceMask) != 0) {
                long k = pack3DKey(cx, cz + 1, sy);
                markReachable(buildingReachable, buildingColumns, k, cx, cz + 1, sy, 1);
                bfsQEnqueue(cx, cz + 1, sy, 1);
            }
        }

        // 北 (cz-1)
        long effNorth = reachableFaces[5] & se.northFaceMask;
        if (effNorth != 0) {
            ChunkColumn ncol = columnMap.get(packKey(cx, cz - 1));
            SectionEntry nse = (ncol != null) ? ncol.section(sy) : null;
            opensIntoAir |= nse == null;
            if (nse != null && (effNorth & nse.southFaceMask) != 0) {
                long k = pack3DKey(cx, cz - 1, sy);
                markReachable(buildingReachable, buildingColumns, k, cx, cz - 1, sy, 1);
                bfsQEnqueue(cx, cz - 1, sy, 1);
            }
        }
        // 孤立平台下方可能恰有同列的灯。起点本身无法证明这一列已搜索完。
        if (opensIntoAir && bfsQHead == bfsQTail) {
            buildingColumns.clear();
            return true;
        }
        return false;
    }

    // ── localFloodFill 跨调用复用的缓存 ──
    private final long[] floodFaceMasks = new long[6];
    private final long[] floodVisited = new long[64];
    private final int[] floodQueue = new int[4096]; // 16×16×16 区段内非完全不透明方块的最大数量。

    /**
     * 从指定位置在单个 16×16×16 区段内按方块洪泛。返回六个 64 位掩码，表示各面上能够到达的子区域，
     * 每面含 8×8 个子区域，每个子区域为 2×2 个方块。
     *
     * <p>复用实例缓冲区，每次重算可减少约 16 KB 的短期分配。
     * @return {@code long[6]}，顺序为上、下、东、西、南、北
     */
    private long[] localFloodFill(long[] opacity, int startX, int startY, int startZ) {
        long[] faceMasks = floodFaceMasks;
        Arrays.fill(faceMasks, 0L);

        // 检查起点本身是否不透明。
        int startBit = (startY << 8) | (startZ << 4) | startX;
        if ((opacity[startBit >> 6] & (1L << (startBit & 63))) != 0) {
            // 玩家位于不透明方块内部时，保守地返回所有方向开放。
            Arrays.fill(faceMasks, -1L);
            return faceMasks;
        }

        // 在 16×16×16 区段内通过非完全不透明方块进行 BFS。
        // 将 (x,y,z) 编码为单个 short，值为 (y<<8)|(z<<4)|x，避免分配 int[]。
        long[] visited = floodVisited;
        Arrays.fill(visited, 0L);
        visited[startBit >> 6] |= 1L << (startBit & 63);
        int[] floodQueue = this.floodQueue;
        int head = 0, tail = 0;
        floodQueue[tail++] = (startY << 8) | (startZ << 4) | startX;

        while (head < tail) {
            int encoded = floodQueue[head++];
            int x = encoded & 0xF;
            int z = (encoded >> 4) & 0xF;
            int y = (encoded >> 8) & 0xF;

            // 记录触及的面子区域，采用与 BlockQuadEmitter 一致的映射。
            if (y == 15) faceMasks[0] |= 1L << ((z >> 1) * 8 + (x >> 1));
            if (y == 0)  faceMasks[1] |= 1L << ((z >> 1) * 8 + (x >> 1));
            if (x == 15) faceMasks[2] |= 1L << ((y >> 1) * 8 + (z >> 1));
            if (x == 0)  faceMasks[3] |= 1L << ((y >> 1) * 8 + (z >> 1));
            if (z == 15) faceMasks[4] |= 1L << ((y >> 1) * 8 + (x >> 1));
            if (z == 0)  faceMasks[5] |= 1L << ((y >> 1) * 8 + (x >> 1));

            // 沿六个相邻方向扩展。
            if (x < 15) { int nb = encoded + 1;      int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
            if (x > 0)  { int nb = encoded - 1;      int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
            if (z < 15) { int nb = encoded + 16;     int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
            if (z > 0)  { int nb = encoded - 16;     int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
            if (y < 15) { int nb = encoded + 256;    int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
            if (y > 0)  { int nb = encoded - 256;    int idx = nb >> 6; long m = 1L << (nb & 63); if ((visited[idx] & m) == 0 && (opacity[idx] & m) == 0) { visited[idx] |= m; floodQueue[tail++] = nb; } }
        }

        return faceMasks;
    }

    /**
     * 新增区段时在已发布集合中做局部增量洪泛。若新区段与可达邻区段相连，则将它加入并向外扩展。
     *
     * <p>重建期间，队列和临时集合归当前构建任务使用。此时新增区段只需标记下一次重建，由后续重建处理。
     * 若直接扩展已发布集合，当前重建发布后会覆盖这次扩展，造成光源再次熄灭并闪烁。
     */
    private void expandReachability(int cx, int cz, int sy) {
        if (floodBuildInFlight) {
            reachabilityDirty = true;
            return;
        }
        long key = pack3DKey(cx, cz, sy);
        int existingDist = reachable3D.getOrDefault(key, -1);
        if (existingDist >= 0) {
            long start = System.nanoTime();
            bfsQReset();
            bfsQEnqueue(cx, cz, sy, existingDist);
            bfsFlood(reachable3D, bfsCoveredColumns, Long.MAX_VALUE);
            incrementalFloodNanos += System.nanoTime() - start;
            return;
        }

        int neighborDist = minNeighborDistance(cx, cz, sy);
        if (neighborDist >= 0 && withinFloodRadius(cx, cz, sy)) {
            long start = System.nanoTime();
            int dist = neighborDist + 1;
            if (reachabilityIncomplete && cachedSeedFacesValid) {
                bfsCoveredColumns.add(packKey(playerCx, playerCz));
                reachabilityIncomplete = false;
            }
            markReachable(reachable3D, bfsCoveredColumns, key, cx, cz, sy, dist);
            bfsQReset();
            bfsQEnqueue(cx, cz, sy, dist);
            bfsFlood(reachable3D, bfsCoveredColumns, Long.MAX_VALUE);
            incrementalFloodNanos += System.nanoTime() - start;
        }
    }

    /**
     * 返回 (cx, cz, sy) 的水平和垂直相邻区段中最小的可达 BFS 距离，均不可达时返回 -1。
     */
    private int minNeighborDistance(int cx, int cz, int sy) {
        int best = -1;
        ChunkColumn col = columnMap.get(packKey(cx, cz));
        SectionEntry se = null;

        // 垂直相邻区段，检查边界是否开放。
        if (col != null) {
            se = col.section(sy);
            SectionEntry above = col.section(sy + 1);
            if (above != null && yBoundaryOpen(se, above)) {
                int d = reachable3D.getOrDefault(pack3DKey(cx, cz, sy + 1), -1);
                if (d >= 0 && (best < 0 || d < best)) best = d;
            }
            SectionEntry below = col.section(sy - 1);
            if (below != null && yBoundaryOpen(below, se)) {
                int d = reachable3D.getOrDefault(pack3DKey(cx, cz, sy - 1), -1);
                if (d >= 0 && (best < 0 || d < best)) best = d;
            }
        }

        // 水平相邻区段，检查各面是否封闭。
        for (int[] off : HORIZONTAL_OFFSETS) {
            int ncx = cx + off[0], ncz = cz + off[1];
            ChunkColumn ncol = columnMap.get(packKey(ncx, ncz));
            if (ncol != null) {
                SectionEntry nse = ncol.section(sy);
                if (nse == null || !hBoundaryOpen(se, nse, off[0], off[1])) continue;
                int d = reachable3D.getOrDefault(pack3DKey(ncx, ncz, sy), -1);
                if (d >= 0 && (best < 0 || d < best)) best = d;
            }
        }

        return best;
    }

    /** 将区段加入指定的可达集合，并记录其所在列的覆盖状态。 */
    private static void markReachable(LongIntMap into, LongHashSet coveredColumns,
                                      long key3D, int cx, int cz, int sy, int dist) {
        into.put(key3D, dist);
        coveredColumns.add(packKey(cx, cz));
    }

    /**
     * 完整重建和增量扩展共用的 BFS 主循环。持续从队列取出条目写入 {@code into}，直到队列为空或超过 {@code deadline}。
     * 每出队 {@link #FLOOD_DEADLINE_CHECK_INTERVAL} 个条目才检查时钟，确保每个时间片都能推进。到达 floodRadiusChunks 盒状区域的边界后停止扩展。
     *
     * <p>展平的 {@code int[]} 队列跨帧保留，不需要临时分配。
     */
    private void bfsFlood(LongIntMap into, LongHashSet coveredColumns, long deadline) {
        int processed = 0;
        while (bfsQHead < bfsQTail) {
            if ((++processed & (FLOOD_DEADLINE_CHECK_INTERVAL - 1)) == 0
                    && System.nanoTime() >= deadline) {
                return;
            }
            int qi = bfsQHead++ * 4;
            int cx = bfsQBuf[qi], cz = bfsQBuf[qi + 1], sy = bfsQBuf[qi + 2];
            int dist = bfsQBuf[qi + 3];
            int nextDist = dist + 1;

            ChunkColumn col = columnMap.get(packKey(cx, cz));
            if (col == null) continue;
            SectionEntry curSe = col.section(sy);

            SectionEntry upSe = col.section(sy + 1);
            if (upSe != null && yBoundaryOpen(curSe, upSe) && withinFloodRadius(cx, cz, sy + 1)) {
                long upKey = pack3DKey(cx, cz, sy + 1);
                int prev = into.getOrDefault(upKey, -1);
                if (prev < 0 || nextDist < prev) {
                    markReachable(into, coveredColumns, upKey, cx, cz, sy + 1, nextDist);
                    bfsQEnqueue(cx, cz, sy + 1, nextDist);
                }
            }
            SectionEntry dnSe = col.section(sy - 1);
            if (dnSe != null && yBoundaryOpen(dnSe, curSe) && withinFloodRadius(cx, cz, sy - 1)) {
                long dnKey = pack3DKey(cx, cz, sy - 1);
                int prev = into.getOrDefault(dnKey, -1);
                if (prev < 0 || nextDist < prev) {
                    markReachable(into, coveredColumns, dnKey, cx, cz, sy - 1, nextDist);
                    bfsQEnqueue(cx, cz, sy - 1, nextDist);
                }
            }

            for (int[] d : HORIZONTAL_OFFSETS) {
                int ncx = cx + d[0], ncz = cz + d[1];
                if (!withinFloodRadius(ncx, ncz, sy)) continue;
                ChunkColumn ncol = columnMap.get(packKey(ncx, ncz));
                if (ncol == null) continue;
                SectionEntry nse = ncol.section(sy);
                if (nse == null) continue;
                if (!hBoundaryOpen(curSe, nse, d[0], d[1])) continue;
                long nKey = pack3DKey(ncx, ncz, sy);
                int prev = into.getOrDefault(nKey, -1);
                if (prev < 0 || nextDist < prev) {
                    markReachable(into, coveredColumns, nKey, ncx, ncz, sy, nextDist);
                    bfsQEnqueue(ncx, ncz, sy, nextDist);
                }
            }
        }
    }

    private static final int[][] HORIZONTAL_OFFSETS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /**
     * 若水平相邻区段的公共边界上至少有一个 2×2 子区域在两侧同时开放，则返回真。
     * {@code dx} 和 {@code dz} 表示从源到目标的步长，其中一项恰为 ±1，另一项为 0。
     *
     * <p>缺失的区段（null）默认所有位均置 1，即完全开放。
     */
    private static boolean hBoundaryOpen(SectionEntry src, SectionEntry tgt, int dx, int dz) {
        long srcMask, tgtMask;
        if (dx == 1)       { srcMask = (src != null) ? src.eastFaceMask  : -1L;
                             tgtMask = (tgt != null) ? tgt.westFaceMask  : -1L; }
        else if (dx == -1) { srcMask = (src != null) ? src.westFaceMask  : -1L;
                             tgtMask = (tgt != null) ? tgt.eastFaceMask  : -1L; }
        else if (dz == 1)  { srcMask = (src != null) ? src.southFaceMask : -1L;
                             tgtMask = (tgt != null) ? tgt.northFaceMask : -1L; }
        else               { srcMask = (src != null) ? src.northFaceMask : -1L;
                             tgtMask = (tgt != null) ? tgt.southFaceMask : -1L; }
        return (srcMask & tgtMask) != 0;
    }

    /**
     * 光源查询采用混合剔除。
     * <ul>
     *   <li><b>XZ 平面</b>的切比雪夫距离须 &le; {@code cullBlocks >> 4} 个区块。</li>
     *   <li><b>Y 轴</b>上的区段距离绝对值须 &le; {@code cullBlocks >> 4}，还要检查 BFS 可达性以过滤封闭区段。
     *       若整列都未被 BFS 覆盖（例如地面上方存在空气间隔），在允许回退时只检查 Y 距离。</li>
     * </ul>
     * @param cullBlocks 以方块计的距离限制，至少为一个区块
     */
    private boolean isSectionReachableHybrid(int cx, int cz, int sy, int cullBlocks) {
        if (playerCx == Integer.MIN_VALUE) return true;

        // XZ 平面检查切比雪夫距离，先将方块数换算为区块数。
        int maxChunks = cullBlocks >> 4;
        int dx = Math.abs(cx - playerCx);
        int dz = Math.abs(cz - playerCz);
        if (Math.max(dx, dz) > maxChunks) return false;

        // Y 方向检查区段是否处于玩家高度允许的距离内。
        if (playerSy != Integer.MIN_VALUE) {
            int dy = Math.abs(sy - playerSy);
            if (dy > maxChunks) return false;
        }

        // Y 方向通过列内 BFS 可达性过滤不连通的区段。
        if (playerSy == Integer.MIN_VALUE) return true;
        ensureReachability();
        if (reachable3D.isEmpty()) return true; // BFS 尚无起点。

        // 若 BFS 可直接到达此区段，则显示。
        if (reachable3D.containsKey(pack3DKey(cx, cz, sy))) return true;

        // 对于已发布的洪泛尚未覆盖的列，若起点信息不完整，
        // 或能够覆盖该列的重建尚在进行，
        // 仍允许绘制。这样在重建过程中加载的列
        // 就不会在重建完成前暂时变暗。
        // 若该列已有覆盖而指定区段不可达，则在两种情况下都继续剔除，
        // 使封闭洞穴在构建期间仍能保持剔除状态。
        if (!bfsCoveredColumns.contains(packKey(cx, cz))) {
            return reachabilityIncomplete || floodBuildInFlight;
        }

        // BFS 覆盖了该列，却没有到达当前区段，
        // 说明它位于封闭边界的上方或下方，应予剔除。
        return false;
    }

    /** 当整个区块列都在光源剔除的 XZ 范围之外时返回假。 */
    public boolean isColumnWithinLightCullRange(int cx, int cz) {
        if (playerCx == Integer.MIN_VALUE) return true;
        int maxChunks = lightCullBlocks >> 4;
        return Math.max(Math.abs(cx - playerCx), Math.abs(cz - playerCz)) <= maxChunks;
    }

    /** 判断区段是否足够近且连通，以便保留其光源。 */
    public boolean isSectionReachableForLights(int cx, int cz, int sy) {
        return isSectionReachableHybrid(cx, cz, sy, lightCullBlocks);
    }

    /** 返回当前可达集合中的区段数量。 */
    public int reachableCount() {
        ensureReachability();
        return reachable3D.size();
    }

    private static boolean yBoundaryOpen(SectionEntry lowerSe, SectionEntry upperSe) {
        long lowerTopMask = (lowerSe != null) ? lowerSe.topFaceMask : -1L;
        long upperBottomMask = (upperSe != null) ? upperSe.bottomFaceMask : -1L;

        return (lowerTopMask & upperBottomMask) != 0;
    }

    private static int clampSy(ChunkColumn col, int target) {
        int minSy = Integer.MAX_VALUE, maxSy = Integer.MIN_VALUE;
        List<SectionEntry> entries = col.sectionEntries();
        for (int i = 0, count = entries.size(); i < count; i++) {
            int sy = entries.get(i).sy;
            if (sy < minSy) minSy = sy;
            if (sy > maxSy) maxSy = sy;
        }
        return Math.max(minSy, Math.min(maxSy, target));
    }

    /**
     * 把 (cx, cz, sy) 编码为可达集合的单个 long 键。cx 占 [40..63] 位（24 位，约 ±800 万），cz 占 [16..39] 位（24 位），sy 占 [0..15] 位（16 位，约 ±32768）。
     */
    private static long pack3DKey(int cx, int cz, int sy) {
        return ((long)(cx & 0xFFFFFFL) << 40)
             | ((long)(cz & 0xFFFFFFL) << 16)
             | (sy & 0xFFFFL);
    }

    /** 清除地形逻辑所有权，返回待按预算回收的光源。 */
    public List<RemixLight> clearForRetirement() {
        List<RemixLight> retired = new ArrayList<>();
        for (ChunkColumn col : columnMap.values()) {
            for (SectionEntry section : col.sectionEntries()) {
                for (TerrainLight record : section.lightEntries) retired.add(record.light);
            }
        }
        for (ChunkColumn col : columnMap.values()) {
            col.clearSections();
        }
        columnMap.clear();
        reachable3D.clear();
        bfsCoveredColumns.clear();
        buildingReachable.clear();
        buildingColumns.clear();
        floodBuildInFlight = false;
        buildingIncomplete = false;
        incrementalFloodNanos = 0;
        bfsQReset();
        reachabilityDirty = true;
        reachabilityEnsured = false;
        reachabilityIncomplete = false;
        lastRecomputeNanos = 0;
        playerCx = Integer.MIN_VALUE;
        playerCz = Integer.MIN_VALUE;
        playerSy = Integer.MIN_VALUE;
        playerBlockX = Integer.MIN_VALUE;
        playerBlockY = Integer.MIN_VALUE;
        playerBlockZ = Integer.MIN_VALUE;
        cachedSeedSection = null;
        cachedSeedFacesValid = false;
        return retired;
    }

    private ChunkColumn getOrCreateColumn(int cx, int cz) {
        long key = packKey(cx, cz);
        ChunkColumn column = columnMap.get(key);
        if (column != null) return column;

        column = new ChunkColumn(cx, cz);
        columnMap.put(key, column);
        return column;
    }

    public static long packKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
