/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.core.terrain.SectionCapture;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 把区块构建工作线程生成的区段数据传给渲染线程的线程安全队列。
 */
public final class BlockDataQueue {

    private static final int DEFAULT_MAX_PENDING_ITEMS = 512;
    private static final long DEFAULT_MAX_PENDING_BYTES = 128L * 1024L * 1024L;
    private static final int DEFAULT_MAX_DRAIN_ITEMS = 32;
    private static final long DEFAULT_MAX_DRAIN_BYTES = 8L * 1024L * 1024L;
    private static final int MAX_PENDING_ITEMS = Math.max(16,
            Integer.getInteger("rtxremix.blockDataQueue.maxPendingItems", DEFAULT_MAX_PENDING_ITEMS));
    private static final long MAX_PENDING_BYTES = Math.max(16L * 1024L * 1024L,
            Long.getLong("rtxremix.blockDataQueue.maxPendingBytes", DEFAULT_MAX_PENDING_BYTES));
    private static final int MAX_DRAIN_ITEMS = Math.max(1,
            Integer.getInteger("rtxremix.blockDataQueue.maxDrainItems", DEFAULT_MAX_DRAIN_ITEMS));
    private static final long MAX_DRAIN_BYTES = Math.max(4L * 1024L * 1024L,
            Long.getLong("rtxremix.blockDataQueue.maxDrainBytes", DEFAULT_MAX_DRAIN_BYTES));
    // 队列已满时，生产者最多可等待这么长时间。超时后丢弃最早入队的捕获结果，
    // 以便继续处理。生产者是原版共享的区块工作线程，
    // 等待期间一直占用 ChunkBuilder 缓冲区槽位。
    // 若无限期挂起，整个世界都会停止加载。消费停滞或速度长期跟不上时，
    // 宁可重新捕获，也不能冻结整个工作线程池。
    private static final long DEFAULT_PUBLISH_WAIT_BUDGET_NS = Math.max(50_000_000L,
            Long.getLong("rtxremix.blockDataQueue.publishWaitBudgetNs", 500_000_000L));
    private static volatile long publishWaitBudgetNs = DEFAULT_PUBLISH_WAIT_BUDGET_NS;
    private static final long EVICTION_RETRY_WAIT_NS = 50_000_000L;

    private static final AtomicLong BACKPRESSURE_WAITS = new AtomicLong();
    private static final AtomicLong BACKPRESSURE_EVICTIONS = new AtomicLong();
    private static final AtomicLong NEXT_CHUNK_TOKEN = new AtomicLong();
    private static final AtomicLong NEXT_QUEUE_GENERATION = new AtomicLong();
    private static final AtomicReference<QueueState> STATE =
            new AtomicReference<>(new QueueState(allocateQueueGeneration()));

    /** 开始捕获时同时记录世界代次和本次区块加载的标识。 */
    public static final class CaptureToken {
        private final long queueGeneration;
        private final long chunkToken;

        CaptureToken(long queueGeneration, long chunkToken) {
            this.queueGeneration = queueGeneration;
            this.chunkToken = chunkToken;
        }

        public long queueGeneration() { return queueGeneration; }
        public long chunkToken() { return chunkToken; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof CaptureToken)) return false;
            CaptureToken token = (CaptureToken) other;
            return queueGeneration == token.queueGeneration
                    && chunkToken == token.chunkToken;
        }

        @Override
        public int hashCode() {
            int result = (int) (queueGeneration ^ (queueGeneration >>> 32));
            result = 31 * result + (int) (chunkToken ^ (chunkToken >>> 32));
            return result;
        }
    }

    /** 捕获数据的标识在渲染线程应用前保持不变。 */
    public static final class QueuedCapture {
        private final SectionCapture data;
        private final CaptureToken capture;

        QueuedCapture(SectionCapture data, CaptureToken capture) {
            this.data = data;
            this.capture = capture;
        }

        public SectionCapture data() { return data; }
        public CaptureToken capture() { return capture; }
    }

    /**
     * 记录因队列压力而丢弃捕获结果的区段。渲染线程必须重新标记它，让原版重建，否则地形会一直过期，直到其他更新碰巧触及它。
     */
    public static final class EvictedSection {
        private final int x;
        private final int y;
        private final int z;

        EvictedSection(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public int x() { return x; }
        public int y() { return y; }
        public int z() { return z; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof EvictedSection)) return false;
            EvictedSection section = (EvictedSection) other;
            return x == section.x && y == section.y && z == section.z;
        }

        @Override
        public int hashCode() {
            int result = x;
            result = 31 * result + y;
            return 31 * result + z;
        }

        @Override
        public String toString() {
            return "EvictedSection[x=" + x + ", y=" + y + ", z=" + z + "]";
        }
    }

    private static final class QueuedSectionData {
        final QueuedCapture capture;
        final long bytes;

        QueuedSectionData(QueuedCapture capture, long bytes) {
            this.capture = capture;
            this.bytes = bytes;
        }
    }

    private static final class QueueState {
        final long generation;
        final ConcurrentLinkedQueue<QueuedSectionData> queue = new ConcurrentLinkedQueue<>();
        final ConcurrentHashMap<Long, Long> chunkTokens = new ConcurrentHashMap<>();
        final AtomicInteger reservedItems = new AtomicInteger();
        final AtomicLong reservedBytes = new AtomicLong();
        final AtomicInteger pendingItems = new AtomicInteger();
        final AtomicLong pendingBytes = new AtomicLong();
        final AtomicInteger activePublishers = new AtomicInteger();
        final AtomicBoolean closed = new AtomicBoolean();
        final ReentrantLock capacityLock = new ReentrantLock();
        final Condition capacityChanged = capacityLock.newCondition();
        final AtomicInteger capacityWaiters = new AtomicInteger();
        final ConcurrentLinkedQueue<EvictedSection> evictedSections =
                new ConcurrentLinkedQueue<>();

        QueueState(long generation) {
            this.generation = generation;
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            signalCapacityWaiters();
            discardRetiredDataIfQuiescent();
        }

        void signalCapacityWaiters() {
            if (capacityWaiters.get() == 0) return;
            capacityLock.lock();
            try {
                capacityChanged.signalAll();
            } finally {
                capacityLock.unlock();
            }
        }

        void discardRetiredDataIfQuiescent() {
            if (closed.get() && activePublishers.get() == 0) {
                QueuedSectionData retired;
                while ((retired = queue.poll()) != null) {
                    releaseMeshData(retired.capture.data());
                }
            }
        }
    }

    private BlockDataQueue() {}

    /** 返回当前捕获标识，必要时为已加载的区块创建新标识。 */
    public static CaptureToken beginCapture(int cx, int cz) {
        QueueState state = STATE.get();
        long key = packChunkKey(cx, cz);
        long chunkToken = state.chunkTokens.computeIfAbsent(
                key, ignored -> allocateChunkToken());
        return new CaptureToken(state.generation, chunkToken);
    }

    /** 使此次区块卸载事件之前开始的捕获全部失效。 */
    public static void markChunkUnloaded(int cx, int cz) {
        QueueState state = STATE.get();
        state.chunkTokens.remove(packChunkKey(cx, cz));
        state.signalCapacityWaiters();
    }

    /**
     * 传入在 SectionBuilder.build 入口记录的标识，并接管捕获的网格数据。若丢弃捕获结果，就在这里释放网格，否则随队列条目交给渲染线程。
     */
    public static void enqueue(SectionCapture data, CaptureToken capture) {
        QueueState state = STATE.get();
        if (state.generation != capture.queueGeneration()
                || !isCurrentChunkToken(state, data, capture.chunkToken())) {
            releaseMeshData(data);
            return;
        }

        long bytes = estimateBytes(data);
        if (!acquireCapacity(state, data, capture, bytes)) {
            releaseMeshData(data);
            return;
        }

        if (!beginPublish(state)) {
            releaseCapacity(state, bytes);
            state.signalCapacityWaiters();
            releaseMeshData(data);
            return;
        }
        try {
            if (!isCaptureCurrent(state, data, capture)) {
                releaseCapacity(state, bytes);
                state.signalCapacityWaiters();
                releaseMeshData(data);
                return;
            }

            // 先更新计数，再发布队列节点，
            // 确保渲染线程不会在条目计入统计前就将其取走。
            state.pendingItems.incrementAndGet();
            state.pendingBytes.addAndGet(bytes);
            state.queue.add(new QueuedSectionData(new QueuedCapture(data, capture), bytes));
        } finally {
            endPublish(state);
        }
    }

    /**
     * 渲染线程每帧调用一次，把限定数量的待处理方块生成数据移入指定列表，并返回条目数。
     */
    public static int drain(List<QueuedCapture> out) {
        QueueState state = STATE.get();
        int removedCount = 0;
        int outputCount = 0;
        long bytes = 0;
        while (true) {
            QueuedSectionData next = state.queue.peek();
            if (next == null) {
                break;
            }
            if (removedCount >= MAX_DRAIN_ITEMS
                    || (removedCount > 0 && (bytes >= MAX_DRAIN_BYTES
                    || next.bytes > MAX_DRAIN_BYTES - bytes))) {
                break;
            }

            next = state.queue.poll();
            if (next == null) continue;

            state.pendingItems.decrementAndGet();
            state.pendingBytes.addAndGet(-next.bytes);
            releaseCapacity(state, next.bytes);

            if (isCurrent(next.capture)) {
                out.add(next.capture);
                outputCount++;
            } else {
                releaseMeshData(next.capture.data());
            }
            removedCount++;
            bytes += next.bytes;
        }
        if (removedCount > 0) state.signalCapacityWaiters();
        return outputCount;
    }

    /** 丢弃全部待处理数据，例如在世界卸载时调用。 */
    public static void clear() {
        QueueState retired = STATE.getAndSet(new QueueState(allocateQueueGeneration()));
        retired.close();
    }

    public static int pendingCount() {
        return STATE.get().pendingItems.get();
    }

    public static long pendingBytes() {
        return STATE.get().pendingBytes.get();
    }

    public static long drainBackpressureWaits() {
        return BACKPRESSURE_WAITS.getAndSet(0);
    }

    /** 当前因队列压力而丢弃的捕获结果，每个都需要重新捕获一次。 */
    public static long drainBackpressureEvictions() {
        return BACKPRESSURE_EVICTIONS.getAndSet(0);
    }

    /**
     * 取出因队列压力丢弃了捕获结果的区段，供渲染线程重新标记并由原版重建。切换世界时，过期条目随队列其余状态一并清除。
     */
    public static int drainEvictedSections(List<EvictedSection> out, int maxItems) {
        QueueState state = STATE.get();
        int drained = 0;
        EvictedSection section;
        while (drained < maxItems && (section = state.evictedSections.poll()) != null) {
            out.add(section);
            drained++;
        }
        return drained;
    }

    /** 重新验证渲染线程跨帧保留的数据。 */
    public static boolean isCurrent(QueuedCapture queued) {
        QueueState state = STATE.get();
        CaptureToken capture = queued.capture();
        return state.generation == capture.queueGeneration()
                && !state.closed.get()
                && isCurrentChunkToken(state, queued.data(), capture.chunkToken());
    }

    static int trackedChunkCount() {
        return STATE.get().chunkTokens.size();
    }

    static int maxPendingItemsForTest() {
        return MAX_PENDING_ITEMS;
    }

    static long maxPendingBytesForTest() {
        return MAX_PENDING_BYTES;
    }

    /** 新预算只适用于此后开始等待的生产者，返回先前的预算。 */
    static long setPublishWaitBudgetNsForTest(long nanos) {
        long previous = publishWaitBudgetNs;
        publishWaitBudgetNs = nanos;
        return previous;
    }

    private static boolean acquireCapacity(QueueState state, SectionCapture data,
                                           CaptureToken capture, long bytes) {
        if (!isCaptureCurrent(state, data, capture)) return false;
        if (tryReserveCapacity(state, bytes)) return true;

        // WorldRenderer 可能同步重建附近区块。
        // 它也是唯一的消费者，如果在此等待，队列就永远无法腾出容量。
        // 工作线程的捕获结果仍受两项限制。
        if (isRenderThread()) {
            state.reservedItems.incrementAndGet();
            state.reservedBytes.addAndGet(bytes);
            return true;
        }

        // 每轮等待只读取一次预算。预算变更仅作用于之后开始等待的生产者，
        // 不影响已经计入等待状态的线程。
        long waitBudgetNs = publishWaitBudgetNs;
        BACKPRESSURE_WAITS.incrementAndGet();
        try {
            state.capacityLock.lockInterruptibly();
            state.capacityWaiters.incrementAndGet();
            try {
                while (isCaptureCurrent(state, data, capture)) {
                    if (tryReserveCapacity(state, bytes)) return true;
                    if (waitBudgetNs > 0L) {
                        waitBudgetNs = state.capacityChanged.awaitNanos(waitBudgetNs);
                        continue;
                    }
                    // 整个等待期都没有释放空间，说明消费停滞或速度严重落后。
                    // 丢弃最早入队的捕获结果，让生产者能够继续。
                    // 队列先进先出，队首数据最旧，
                    // 也恰好是下一次将要消费的条目。
                    if (evictIntoReservation(state, data, bytes)) return true;
                    // 容量已被其他生产者预留，但它们尚未完成入队，
                    // 因此再短暂等待一次。
                    waitBudgetNs = EVICTION_RETRY_WAIT_NS;
                }
                return false;
            } finally {
                state.capacityWaiters.decrementAndGet();
                state.capacityLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 取走队首但不发布，直至这些条目预留的字节数足以容纳 {@code bytes}，再把额度直接交给调用方。
     * 若先释放再重新申请，无锁快速路径中的生产者可能抢先占用，导致不必要的第二次淘汰。
     * 若队列已空，则释放已取走的全部额度并返回 false。
     */
    private static boolean evictIntoReservation(QueueState state, SectionCapture incoming,
                                                long bytes) {
        long held = evictQueueHead(state, incoming);
        if (held < 0L) return false;

        int foldedItems = 0;
        while (!tryReserveBytes(state, held, bytes)) {
            long next = evictQueueHead(state, incoming);
            if (next < 0L) {
                releaseCapacity(state, held);
                state.signalCapacityWaiters();
                return false;
            }
            // 后续取出的每个队首条目都额外提供一个调用方不需要的槽位。
            state.reservedItems.decrementAndGet();
            foldedItems++;
            held += next;
        }
        if (foldedItems > 0 || held > bytes) state.signalCapacityWaiters();
        return true;
    }

    /**
     * 取走队首但不发布，返回其预留字节数，调用方同时接管条目槽位。队列为空时返回 -1。
     * 若队首属于其他区段且仍有效，记录该区段，供渲染线程标记原版重建。已卸载区块无需重新捕获，
     * 与即将入队的结果属于同一区段时，旧结果会被新捕获替代。
     */
    private static long evictQueueHead(QueueState state, SectionCapture incoming) {
        QueuedSectionData head = state.queue.poll();
        if (head == null) return -1L;

        state.pendingItems.decrementAndGet();
        state.pendingBytes.addAndGet(-head.bytes);
        releaseMeshData(head.capture.data());

        SectionCapture sacrificed = head.capture.data();
        if (isCurrent(head.capture) && !sameSection(sacrificed, incoming)) {
            BACKPRESSURE_EVICTIONS.incrementAndGet();
            state.evictedSections.add(new EvictedSection(
                    sacrificed.sectionX(), sacrificed.sectionY(), sacrificed.sectionZ()));
        }
        return head.bytes;
    }

    private static boolean tryReserveCapacity(QueueState state, long bytes) {
        if (state.closed.get() || !tryReserveItem(state)) return false;
        if (tryReserveBytes(state, 0L, bytes)) return true;

        state.reservedItems.decrementAndGet();
        state.signalCapacityWaiters();
        return false;
    }

    private static boolean tryReserveItem(QueueState state) {
        while (true) {
            int items = state.reservedItems.get();
            if (items >= MAX_PENDING_ITEMS) return false;
            if (state.reservedItems.compareAndSet(items, items + 1)) return true;
        }
    }

    /**
     * 把调用方预留的字节数从 {@code held}（首次申请为零）调整到 {@code wanted}。增加额度时须同时容纳其他预留，
     * 但队列空闲时总会接受唯一的捕获结果，避免超大区段长期无法入队。
     */
    private static boolean tryReserveBytes(QueueState state, long held, long wanted) {
        while (true) {
            long reserved = state.reservedBytes.get();
            long others = reserved - held;
            if (wanted > held && others > 0 && wanted > MAX_PENDING_BYTES - others) return false;
            if (state.reservedBytes.compareAndSet(reserved, reserved + wanted - held)) return true;
        }
    }

    private static void releaseCapacity(QueueState state, long bytes) {
        state.reservedBytes.addAndGet(-bytes);
        state.reservedItems.decrementAndGet();
    }

    private static boolean beginPublish(QueueState state) {
        state.activePublishers.incrementAndGet();
        if (!state.closed.get() && STATE.get() == state) return true;
        endPublish(state);
        return false;
    }

    private static void endPublish(QueueState state) {
        state.activePublishers.decrementAndGet();
        state.discardRetiredDataIfQuiescent();
    }

    private static boolean isCaptureCurrent(QueueState state, SectionCapture data,
                                            CaptureToken capture) {
        return STATE.get() == state
                && !state.closed.get()
                && state.generation == capture.queueGeneration()
                && isCurrentChunkToken(state, data, capture.chunkToken());
    }

    private static boolean isRenderThread() {
        return Thread.currentThread().getName().equals("Render thread");
    }

    private static long estimateBytes(SectionCapture data) {
        return data.estimatedQueueBytes();
    }

    private static void releaseMeshData(SectionCapture data) {
        data.release();
    }

    private static boolean isCurrentChunkToken(QueueState state, SectionCapture data,
                                               long captureChunkToken) {
        Long current = state.chunkTokens.get(packChunkKey(
                data.sectionX(), data.sectionZ()));
        return current != null && current == captureChunkToken;
    }

    private static boolean sameSection(SectionCapture left, SectionCapture right) {
        return left.sectionX() == right.sectionX()
                && left.sectionY() == right.sectionY()
                && left.sectionZ() == right.sectionZ();
    }

    private static long allocateChunkToken() {
        long token = NEXT_CHUNK_TOKEN.incrementAndGet();
        if (token == 0) {
            throw new IllegalStateException("Chunk capture token space exhausted");
        }
        return token;
    }

    private static long allocateQueueGeneration() {
        long generation = NEXT_QUEUE_GENERATION.incrementAndGet();
        if (generation == 0) {
            throw new IllegalStateException("Block-data queue generation space exhausted");
        }
        return generation;
    }

    private static long packChunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
