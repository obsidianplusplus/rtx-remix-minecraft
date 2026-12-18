/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.google.common.collect.Comparators;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/**
 * 控制集成服务器向本地客户端发送区块的节奏。
 *
 * <p>原版 {@code ChunkDataSender} 视本地连接为零开销，每刻将玩家待接收的全部区块一次发出，忽略客户端请求的速率。
 * 客户端在渲染线程的同一次 {@code MinecraftClient.runTasks} 中处理整批数据。渲染距离为 32 时，跨越区块边界会在一帧内接收整行 65 列，
 * 进入世界时则是整个圆形区域。仅反序列化就耗时数毫秒，后续数帧还会集中触发区段重建和 Remix 捕获。相比之下，远程服务器每刻最多发送最近的 64 个区块。
 *
 * <p>批量大小按渲染线程实际应用每个区块的开销决定。在 {@code ClientChunkManager.loadChunkFromPacket} 前后计时并取移动平均值。
 * 原版请求值（{@code ChunkBatchSizeCalculator}）不适用于本地连接，它测量 Netty 线程分发整批消息的时间，未计入实际应用开销，
 * 所以在任何机器上都会达到 64 的上限。处理边缘批次时，在每刻应用预算能容纳的区块数和数量上限中取较小值。
 * 时间预算保护较慢的机器。例如在 N1X 上每块耗时 130 微秒时，每刻约可处理 8 块。即使应用开销很低，数量上限也能把整行分散到数刻，
 * 因为整行触发的重建与捕获对帧时间的影响远大于反序列化。大量积压时按剩余量的一定比例发送，同样受较大的积压时间预算和数量上限约束。
 * 这样进入世界时仍能在数秒内由近及远地加载整个区域。在上下限之间，每刻发送剩余量的十分之一，积压按等比递减。
 * 以下为模型推算，未经实测。假设所有区块均已就绪、没有新增且每刻一批，渲染距离为 32 的初始区域最多有 4225 列。
 * 按数量上限约需 40 刻（两秒），每块耗时 130 微秒时则受时间预算约束，约需 75 刻。
 *
 * <p>相邻批次的发送时间相差一刻，步行时难以察觉。持续飞行时待发送集合会扩大，直至所占比例超过下限，
 * 发送速率也随积压增长，避免因上限固定而越落越远。
 *
 * <p>卸载也采用类似策略。原版在区块列离开玩家区块过滤范围时立即写入 {@code UnloadChunkS2CPacket}，因此一次越界会让后方一行 65 次卸载
 * 与前方区块数据在客户端一起处理。发送器将卸载排入 {@link PacedUnloadQueue}，以独立预算每刻处理一次，预算依据客户端真正执行卸载的实测耗时计算。
 * 排队期间若重新加入该列就取消卸载。若列已到达客户端区块环形缓存最外圈，则忽略预算在当刻发送，因为超出缓存范围后客户端会忽略卸载。
 * 卸载在客户端没有昂贵的后续工作，因此不设数量上限。收发两项预算彼此独立，可相加。越界时前方区块数据和后方卸载一起到达，
 * 预计最多会用到两项额度之和。此估计来自移动平均，向上取整到完整区块，最外圈又可突破预算，因此不构成客户端单次处理时间的硬性上限。
 *
 * <p>设置 {@code -Drtxremix.chunk.localBatchPacing=false} 可恢复原版一次发送整批和立即卸载的行为。
 * {@code -Drtxremix.chunk.localBatchBudgetMs} 指定边缘批次每刻在渲染线程上的应用时间，{@code -Drtxremix.chunk.localBacklogBudgetMs} 指定大量积压时的时间。
 * {@code -Drtxremix.chunk.localBatchMaxChunks} 与 {@code -Drtxremix.chunk.localBacklogMaxChunks} 分别设置两种数量上限，
 * {@code -Drtxremix.chunk.localBatchBacklogDivisor} 控制每刻处理剩余积压的比例。
 * 设置 {@code -Drtxremix.chunk.localUnloadPacing=false} 可单独恢复立即卸载。{@code -Drtxremix.chunk.localUnloadBudgetMs} 指定渲染线程每刻卸载的预算，
 * 积压预算与比例除数则与发送共用。配置低于最小值时会报告并改用默认值。
 */
public final class LocalChunkBatchPacing {

    private static final Logger LOGGER = LoggerFactory.getLogger(LocalChunkBatchPacing.class);
    private static final String ENABLED_PROPERTY = "rtxremix.chunk.localBatchPacing";
    private static final String BATCH_BUDGET_PROPERTY = "rtxremix.chunk.localBatchBudgetMs";
    private static final String BACKLOG_BUDGET_PROPERTY = "rtxremix.chunk.localBacklogBudgetMs";
    private static final String BACKLOG_DIVISOR_PROPERTY = "rtxremix.chunk.localBatchBacklogDivisor";
    private static final String BATCH_MAX_CHUNKS_PROPERTY = "rtxremix.chunk.localBatchMaxChunks";
    private static final String BACKLOG_MAX_CHUNKS_PROPERTY = "rtxremix.chunk.localBacklogMaxChunks";
    private static final String UNLOAD_ENABLED_PROPERTY = "rtxremix.chunk.localUnloadPacing";
    private static final String UNLOAD_BUDGET_PROPERTY = "rtxremix.chunk.localUnloadBudgetMs";
    private static final double DEFAULT_BATCH_BUDGET_MS = 1.0;
    private static final double DEFAULT_BACKLOG_BUDGET_MS = 10.0;
    private static final int DEFAULT_BACKLOG_DIVISOR = 10;
    /**
     * 大致等于桌面设备上应用成本较高时，仅按时间预算计算的边缘批次数。应用成本较低时也维持这种分批粒度。
     */
    private static final int DEFAULT_BATCH_MAX_CHUNKS = 24;
    private static final int DEFAULT_BACKLOG_MAX_CHUNKS = 240;
    private static final double DEFAULT_UNLOAD_BUDGET_MS = 1.0;
    /** 首次测量前的单区块应用成本估计，取桌面设备和 N1X 之间的值。 */
    static final long PRIOR_APPLY_NANOS = 100_000L;
    /** 首次测量前对一次实际卸载成本的估计，取值依据与应用成本相同。 */
    static final long PRIOR_UNLOAD_NANOS = 30_000L;

    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty(ENABLED_PROPERTY, "true"));
    private static final double BATCH_BUDGET_MS =
            positiveOrDefault(BATCH_BUDGET_PROPERTY, System.getProperty(BATCH_BUDGET_PROPERTY), DEFAULT_BATCH_BUDGET_MS);
    private static final double BACKLOG_BUDGET_MS =
            positiveOrDefault(BACKLOG_BUDGET_PROPERTY, System.getProperty(BACKLOG_BUDGET_PROPERTY), DEFAULT_BACKLOG_BUDGET_MS);
    private static final int BACKLOG_DIVISOR =
            countOrDefault(BACKLOG_DIVISOR_PROPERTY, System.getProperty(BACKLOG_DIVISOR_PROPERTY), DEFAULT_BACKLOG_DIVISOR);
    private static final int BATCH_MAX_CHUNKS =
            countOrDefault(BATCH_MAX_CHUNKS_PROPERTY, System.getProperty(BATCH_MAX_CHUNKS_PROPERTY), DEFAULT_BATCH_MAX_CHUNKS);
    private static final int BACKLOG_MAX_CHUNKS =
            countOrDefault(BACKLOG_MAX_CHUNKS_PROPERTY, System.getProperty(BACKLOG_MAX_CHUNKS_PROPERTY), DEFAULT_BACKLOG_MAX_CHUNKS);

    public static final boolean UNLOAD_ENABLED = unloadEnabledFrom(ENABLED, System.getProperty(UNLOAD_ENABLED_PROPERTY));
    private static final double UNLOAD_BUDGET_MS =
            positiveOrDefault(UNLOAD_BUDGET_PROPERTY, System.getProperty(UNLOAD_BUDGET_PROPERTY), DEFAULT_UNLOAD_BUDGET_MS);

    private static final CostEstimate APPLY_COST = new CostEstimate(PRIOR_APPLY_NANOS);
    private static final CostEstimate UNLOAD_COST = new CostEstimate(PRIOR_UNLOAD_NANOS);

    // 由集成服务器线程写入，渲染线程读取并纳入每帧地形计数器。
    // 区块发送数与卸载发送数按帧求和，
    // 上一个受控批次留下的积压量和上一刻处理后
    // 卸载队列的剩余量按瞬时值记录。
    private static final AtomicInteger PACED_CHUNKS = new AtomicInteger();
    private static final AtomicInteger BACKLOG = new AtomicInteger();
    private static final AtomicInteger PACED_UNLOADS = new AtomicInteger();
    private static final AtomicInteger UNLOAD_BACKLOG = new AtomicInteger();

    private LocalChunkBatchPacing() {
    }

    /** 由客户端区块管理器调用，记录渲染线程应用一个区块的开销。 */
    public static void recordApplyNanos(long nanos) {
        APPLY_COST.record(nanos);
    }

    /**
     * 由客户端区块管理器调用，记录渲染线程实际卸载一个已持有区块列的开销。不存在的列没有卸载成本，不能计入，
     * 否则缩小视距会使估计值趋近零，导致下一次把后方整行卸载同时发出。
     */
    public static void recordUnloadNanos(long nanos) {
        UNLOAD_COST.record(nanos);
    }

    /** 依据实测应用开销和配置的限制，计算本刻应从 {@code pending} 中发送的区块数。 */
    public static int batchSize(int pending) {
        return batchSize(pending, APPLY_COST.averageNanos(), BATCH_BUDGET_MS, BACKLOG_BUDGET_MS, BACKLOG_DIVISOR,
                BATCH_MAX_CHUNKS, BACKLOG_MAX_CHUNKS);
    }

    /**
     * 将积压份额 {@code pending / backlogDivisor} 限制在上下限之间。下限取按每块 {@code applyNanosPerChunk} 的开销在 {@code batchBudgetMs} 内
     * 能处理的区块数与 {@code batchMaxChunks} 的较小值。上限同理，使用 {@code backlogBudgetMs} 和 {@code backlogMaxChunks}，且不低于下限。
     * 返回量不超过待处理数，只要有待处理项就至少为一。
     */
    static int batchSize(int pending, double applyNanosPerChunk, double batchBudgetMs, double backlogBudgetMs,
                         int backlogDivisor, int batchMaxChunks, int backlogMaxChunks) {
        if (pending <= 0) {
            return 0;
        }
        int floor = Math.max(1, Math.min(chunksFor(applyNanosPerChunk, batchBudgetMs), batchMaxChunks));
        int ceiling = Math.max(floor, Math.min(chunksFor(applyNanosPerChunk, backlogBudgetMs), backlogMaxChunks));
        int share = 1 + (pending - 1) / backlogDivisor;
        return Math.min(pending, Math.max(floor, Math.min(ceiling, share)));
    }

    /** 与 {@link #batchSize(int, double, double, double, int, int, int)} 相同，但不限制区块数量。 */
    static int batchSize(int pending, double nanosPerChunk, double batchBudgetMs, double backlogBudgetMs,
                         int backlogDivisor) {
        return batchSize(pending, nanosPerChunk, batchBudgetMs, backlogBudgetMs, backlogDivisor,
                Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    private static int chunksFor(double applyNanosPerChunk, double budgetMs) {
        return (int) Math.ceil(budgetMs * 1_000_000.0 / applyNanosPerChunk);
    }

    /** 按实际卸载的实测开销计算本刻从 {@code queued} 中发送的卸载数。 */
    public static int unloadBatchSize(int queued) {
        return batchSize(queued, UNLOAD_COST.averageNanos(), UNLOAD_BUDGET_MS, BACKLOG_BUDGET_MS, BACKLOG_DIVISOR);
    }

    /**
     * 指定服务端视距下客户端环形缓存的半径。客户端保留与中心切比雪夫距离不超过该值的列，并忽略更远列的卸载。
     * 计算方式与 {@code ClientChunkManager.getChunkMapRadius} 一致。
     */
    public static int clientRingRadius(int serverViewDistance) {
        return Math.max(2, serverViewDistance) + 3;
    }

    /**
     * 从 {@code pending} 中移除最近的 {@code batch} 个就绪区块并按由近及远顺序返回。只有已就绪的区块才能入选，
     * 避免附近尚未就绪的列长期阻挡远处就绪的列。未就绪或未入选的键保留到下一刻，同距离的顺序未定义。
     * @param pending 发送器的待处理区块键集合，将原地修改
     * @param batch 要取出的区块数量
     * @param readyChunk 按键取得就绪区块，仍在生成时返回 null
     * @param key 取得区块在待处理集合中的键
     * @param squaredDistance 到玩家的区块距离平方
     */
    public static <T> List<T> takeNearest(LongSet pending, int batch, LongFunction<T> readyChunk,
                                          ToLongFunction<T> key, ToIntFunction<T> squaredDistance) {
        List<T> selected = pending.longStream()
                .mapToObj(readyChunk)
                .filter(Objects::nonNull)
                .collect(Comparators.least(batch, Comparator.comparingInt(squaredDistance)));
        for (T chunk : selected) {
            pending.remove(key.applyAsLong(chunk));
        }
        return selected;
    }

    /** 记录一次受控批次实际发送的区块数量和剩余积压量。 */
    public static void recordBatch(int sent, int backlogAfter) {
        PACED_CHUNKS.addAndGet(sent);
        BACKLOG.set(backlogAfter);
    }

    /** 返回并清零受控批次累计发送的区块数，供逐帧地形统计使用。 */
    public static int drainPacedChunks() {
        return PACED_CHUNKS.getAndSet(0);
    }

    /** 上次受控批次留下的积压量，供逐帧地形统计使用。 */
    public static int pacedBacklog() {
        return BACKLOG.get();
    }

    /** 渲染线程应用单个区块的实测耗时，单位为微秒，供逐帧地形统计使用。 */
    public static int applyMicrosPerChunk() {
        return (int) Math.round(APPLY_COST.averageNanos() / 1_000.0);
    }

    /** 记录一刻的卸载发送数和处理后的剩余队列长度，队列为空时记为零。 */
    public static void recordUnloadBatch(int sent, int backlogAfter) {
        PACED_UNLOADS.addAndGet(sent);
        UNLOAD_BACKLOG.set(backlogAfter);
    }

    /** 返回并清零受控批次累计发送的卸载数，供逐帧地形统计使用。 */
    public static int drainPacedUnloads() {
        return PACED_UNLOADS.getAndSet(0);
    }

    /** 上一刻处理后仍在队列里的卸载数，供逐帧地形统计使用。 */
    public static int pacedUnloadBacklog() {
        return UNLOAD_BACKLOG.get();
    }

    /** 渲染线程执行一次真实卸载的实测耗时，单位为微秒，供逐帧地形统计使用。 */
    public static int unloadMicrosPerChunk() {
        return (int) Math.round(UNLOAD_COST.averageNanos() / 1_000.0);
    }

    /** 启动时用一行日志记录本次运行的配置。 */
    public static String effectiveStateLine() {
        if (!ENABLED) {
            return "Local chunk batch pacing: off, vanilla single batch and immediate unloads ("
                    + ENABLED_PROPERTY + "=false)";
        }
        String unloads = UNLOAD_ENABLED
                ? ", unloads " + UNLOAD_BUDGET_MS + " ms of measured unload per tick (" + UNLOAD_ENABLED_PROPERTY + "=true)"
                : ", unloads immediate (" + UNLOAD_ENABLED_PROPERTY + "=false)";
        return "Local chunk batch pacing: permitted while RTX capture is on, " + BATCH_BUDGET_MS
                + " ms of measured chunk apply or " + BATCH_MAX_CHUNKS + " chunks per tick, backlog share 1/"
                + BACKLOG_DIVISOR + " up to " + BACKLOG_BUDGET_MS + " ms or " + BACKLOG_MAX_CHUNKS
                + " chunks (" + ENABLED_PROPERTY + "=true)" + unloads;
    }

    /** 卸载节奏有独立开关，但总开关关闭时也必须停用。 */
    static boolean unloadEnabledFrom(boolean masterEnabled, String raw) {
        return masterEnabled && (raw == null || Boolean.parseBoolean(raw));
    }

    /** 时长须为有限正数，否则报告并改用默认值。 */
    static double positiveOrDefault(String property, String raw, double fallback) {
        if (raw == null) {
            return fallback;
        }
        double value = parseDoubleOrNaN(raw);
        if (value > 0.0 && Double.isFinite(value)) {
            return value;
        }
        LOGGER.warn("{}={} is not a positive number; using {}", property, raw, fallback);
        return fallback;
    }

    /** 数量至少为一，否则报告并改用默认值。 */
    static int countOrDefault(String property, String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        int value = parseIntOrZero(raw);
        if (value >= 1) {
            return value;
        }
        LOGGER.warn("{}={} is not a count of at least one; using {}", property, raw, fallback);
        return fallback;
    }

    private static double parseDoubleOrNaN(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static int parseIntOrZero(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 渲染线程应用或卸载一个区块所需时间的指数移动平均。只有渲染线程写入，集成服务器线程读取，使用一个 volatile 字段即可完成同步。
     * 限制单次采样的最大值，以免操作期间的垃圾回收暂停或缺页等停顿被误计为正常开销。
     */
    static final class CostEstimate {
        static final double WEIGHT = 0.1;
        static final long MAX_SAMPLE_NANOS = 5_000_000L;

        private volatile double averageNanos;

        CostEstimate(long priorNanos) {
            averageNanos = priorNanos;
        }

        void record(long nanos) {
            double sample = Math.min(Math.max(nanos, 0L), MAX_SAMPLE_NANOS);
            averageNanos += WEIGHT * (sample - averageNanos);
        }

        double averageNanos() {
            return averageNanos;
        }
    }
}
