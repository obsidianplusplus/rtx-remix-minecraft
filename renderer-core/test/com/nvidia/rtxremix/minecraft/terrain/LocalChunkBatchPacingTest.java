/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalChunkBatchPacingTest {

    /** 7950X 上使用原版完整地表扫描时，渲染线程应用单个区块数据的开销。 */
    private static final double DESKTOP_APPLY_NANOS = 43_000;
    /** N1X 笔记本上的同一开销。 */
    private static final double N1X_APPLY_NANOS = 130_000;
    /** 桌面机使用指定起点的地表扫描后，应用区块数据的大致开销。 */
    private static final double SEEDED_DESKTOP_APPLY_NANOS = 10_000;

    private static int batch(int pending, double applyNanos) {
        return LocalChunkBatchPacing.batchSize(pending, applyNanos, 1.0, 10.0, 10, 24, 240);
    }

    @Test
    void frontierRowIsPacedToTheApplyBudget() {
        // 一行 65 列，预算 1 毫秒，数量上限不生效。
        // 桌面机每个 tick 能处理 1 毫秒 / 43 微秒，向上取整为 24 列。N1X 每列 130 微秒，每个 tick 处理 8 列。
        assertEquals(24, LocalChunkBatchPacing.batchSize(65, DESKTOP_APPLY_NANOS, 1.0, 10.0, 10, 1000, 1000));
        assertEquals(8, LocalChunkBatchPacing.batchSize(65, N1X_APPLY_NANOS, 1.0, 10.0, 10, 1000, 1000));
    }

    @Test
    void frontierBatchIsCappedInChunksWhenTheApplyIsCheap() {
        // 每列 10 微秒时，单看预算能接收 100 个区块，一行可在一个 tick 内处理完。
        // 数量上限保留了跨行 A/B 对照验证过的分批节奏。
        assertEquals(24, batch(65, SEEDED_DESKTOP_APPLY_NANOS));
    }

    @Test
    void largeBacklogIsCappedByTheBacklogBudget() {
        // 加入世界时共 4225 列，每个 tick 取十分之一应为 423 列。
        // 积压处理预算为 10 毫秒，桌面机最多处理 233 列，N1X 最多 77 列。
        assertEquals(233, batch(4225, DESKTOP_APPLY_NANOS));
        assertEquals(77, batch(4225, N1X_APPLY_NANOS));
    }

    @Test
    void largeBacklogIsCappedInChunksWhenTheApplyIsCheap() {
        // 每列 10 微秒时，积压预算可接收 1000 个区块，数量上限将其限制为 240 个。
        assertEquals(240, batch(4225, SEEDED_DESKTOP_APPLY_NANOS));
    }

    @Test
    void backlogShareRulesBetweenTheTwoBudgets() {
        assertEquals(30, batch(300, DESKTOP_APPLY_NANOS));
        assertEquals(30, batch(300, N1X_APPLY_NANOS));
    }

    @Test
    void neverExceedsWhatIsPendingAndAlwaysSendsOne() {
        assertEquals(5, batch(5, DESKTOP_APPLY_NANOS));
        assertEquals(0, batch(0, DESKTOP_APPLY_NANOS));
        // 即使每个区块花 5 毫秒，每次也至少处理一个，积压时处理两个。
        assertEquals(2, batch(65, 5_000_000));
        assertEquals(1, batch(65, 50_000_000));
    }

    @Test
    void chunkCapsNeverLowerTheCeilingBelowTheFloor() {
        // 积压数量上限低于前沿数量上限时，也不能颠倒限制区间的上下界。
        assertEquals(24, LocalChunkBatchPacing.batchSize(4225, SEEDED_DESKTOP_APPLY_NANOS, 1.0, 10.0, 10, 24, 10));
    }

    @Test
    void shippedDefaultsAndPriorGiveTenPerTickUntilMeasured() {
        // 测试 JVM 尚无测量值，使用 100 微秒的初始估计。
        // 1 毫秒预算每个 tick 处理 10 个，10 毫秒积压预算处理 100 个。
        assertEquals(10, LocalChunkBatchPacing.batchSize(65));
        assertEquals(100, LocalChunkBatchPacing.batchSize(4225));
    }

    @Test
    void costEstimateStartsAtThePriorAndFollowsSamples() {
        LocalChunkBatchPacing.CostEstimate estimate = new LocalChunkBatchPacing.CostEstimate(100_000);
        assertEquals(100_000, estimate.averageNanos());
        for (int i = 0; i < 50; i++) {
            estimate.record(40_000);
        }
        assertTrue(Math.abs(estimate.averageNanos() - 40_000) < 1_000);
    }

    @Test
    void costEstimateCapsAStallSample() {
        LocalChunkBatchPacing.CostEstimate estimate = new LocalChunkBatchPacing.CostEstimate(100_000);
        estimate.record(500_000_000L);
        LocalChunkBatchPacing.CostEstimate capped = new LocalChunkBatchPacing.CostEstimate(100_000);
        capped.record(LocalChunkBatchPacing.CostEstimate.MAX_SAMPLE_NANOS);
        assertEquals(capped.averageNanos(), estimate.averageNanos());
    }

    @Test
    void knobsBelowTheirMinimumFallBackToTheDefault() {
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", null, 1.0));
        assertEquals(2.5, LocalChunkBatchPacing.positiveOrDefault("k", "2.5", 1.0));
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", "0", 1.0));
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", "-3", 1.0));
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", "fast", 1.0));
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", "Infinity", 1.0));
        assertEquals(1.0, LocalChunkBatchPacing.positiveOrDefault("k", "NaN", 1.0));
        assertEquals(10, LocalChunkBatchPacing.countOrDefault("k", null, 10));
        assertEquals(4, LocalChunkBatchPacing.countOrDefault("k", "4", 10));
        assertEquals(10, LocalChunkBatchPacing.countOrDefault("k", "0", 10));
        assertEquals(10, LocalChunkBatchPacing.countOrDefault("k", "-1", 10));
        assertEquals(10, LocalChunkBatchPacing.countOrDefault("k", "ten", 10));
    }

    /** 客户端实际卸载一个区块的开销，7950X 经折算约为 10 微秒，N1X 约为 40 微秒。 */
    private static final double DESKTOP_UNLOAD_NANOS = 10_000;
    private static final double N1X_UNLOAD_NANOS = 40_000;

    private static int unloadBatch(int queued, double unloadNanos) {
        return LocalChunkBatchPacing.batchSize(queued, unloadNanos, 1.0, 10.0, 10);
    }

    @Test
    void unloadRowGoesWholeWhereTheUnloadIsCheap() {
        // 每列 10 微秒时，1 毫秒预算足以卸载后方一整行 65 列。
        // 卸载后客户端没有高成本的后续操作，因此不设数量上限。
        assertEquals(65, unloadBatch(65, DESKTOP_UNLOAD_NANOS));
    }

    @Test
    void unloadRowIsSpreadWhereTheUnloadIsDear() {
        assertEquals(25, unloadBatch(65, N1X_UNLOAD_NANOS));
        assertEquals(34, unloadBatch(65, LocalChunkBatchPacing.PRIOR_UNLOAD_NANOS));
    }

    @Test
    void bulkUnloadsFollowTheBacklogRules() {
        assertEquals(250, unloadBatch(4225, N1X_UNLOAD_NANOS));
        assertEquals(423, unloadBatch(4225, DESKTOP_UNLOAD_NANOS));
    }

    @Test
    void shippedUnloadDefaultsAndPriorGiveThirtyFourPerTickUntilMeasured() {
        // 测试 JVM 尚无测量值，使用 30 微秒的初始估计。
        // 1 毫秒预算向上取整后每个 tick 处理 34 个，10 毫秒积压预算处理 334 个。
        assertEquals(34, LocalChunkBatchPacing.unloadBatchSize(65));
        assertEquals(334, LocalChunkBatchPacing.unloadBatchSize(4225));
    }

    @Test
    void clientRingRadiusMirrorsTheClientChunkMap() {
        assertEquals(35, LocalChunkBatchPacing.clientRingRadius(32));
        assertEquals(11, LocalChunkBatchPacing.clientRingRadius(8));
        assertEquals(5, LocalChunkBatchPacing.clientRingRadius(2));
        assertEquals(5, LocalChunkBatchPacing.clientRingRadius(1));
    }

    @Test
    void unloadPacingFollowsTheMasterSwitch() {
        assertTrue(LocalChunkBatchPacing.unloadEnabledFrom(true, null));
        assertTrue(LocalChunkBatchPacing.unloadEnabledFrom(true, "true"));
        assertFalse(LocalChunkBatchPacing.unloadEnabledFrom(true, "false"));
        assertFalse(LocalChunkBatchPacing.unloadEnabledFrom(false, null));
        assertFalse(LocalChunkBatchPacing.unloadEnabledFrom(false, "true"));
    }

    /** 就绪区块由待处理键和到玩家的距离平方表示。就绪表中没有的键仍在生成。 */
    private record Column(long key, int squaredDistance) {
    }

    private static Map<Long, Column> ready(long... keys) {
        Map<Long, Column> map = new HashMap<>();
        for (long key : keys) {
            map.put(key, new Column(key, (int) key));
        }
        return map;
    }

    private static List<Column> take(LongSet pending, int batch, Map<Long, Column> readyColumns) {
        return LocalChunkBatchPacing.takeNearest(pending, batch, readyColumns::get, Column::key, Column::squaredDistance);
    }

    @Test
    void takesTheNearestReadyChunksAndRemovesExactlyThose() {
        // 键也用作距离平方，键 1 尚在等待，未就绪。
        LongSet pending = new LongOpenHashSet(new long[]{7, 1, 3, 9, 5});
        List<Column> taken = take(pending, 2, ready(3, 5, 7, 9));
        assertEquals(List.of(3L, 5L), taken.stream().map(Column::key).toList());
        assertEquals(new LongOpenHashSet(new long[]{1, 7, 9}), pending);
    }

    @Test
    void returnsFewerThanTheBudgetWhenFewAreReady() {
        LongSet pending = new LongOpenHashSet(new long[]{2, 4, 6, 8});
        List<Column> taken = take(pending, 3, ready(4, 8));
        assertEquals(List.of(4L, 8L), taken.stream().map(Column::key).toList());
        assertEquals(new LongOpenHashSet(new long[]{2, 6}), pending);
    }

    @Test
    void leavesThePendingSetUntouchedWhenNothingIsReady() {
        LongSet pending = new LongOpenHashSet(new long[]{2, 4});
        assertTrue(take(pending, 3, ready()).isEmpty());
        assertEquals(new LongOpenHashSet(new long[]{2, 4}), pending);
    }

    @Test
    void aChunkThatBecomesReadyIsTakenOnALaterCall() {
        LongSet pending = new LongOpenHashSet(new long[]{2, 4});
        assertEquals(List.of(4L), take(pending, 1, ready(4)).stream().map(Column::key).toList());
        assertEquals(List.of(2L), take(pending, 1, ready(2)).stream().map(Column::key).toList());
        assertTrue(pending.isEmpty());
    }
}
