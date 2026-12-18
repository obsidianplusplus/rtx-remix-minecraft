/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;

/**
 * 当前时间片的预算耗尽时，对外报告为空的工作队列。
 *
 * <p>形如 {@code while (!queue.isEmpty()) process(queue.poll())} 的消费循环会在达到预算后停止。
 * 其余条目仍在队列中，下一个时间片可以从停止处继续。原版区块可见性的增量传播就采用这种循环。
 * 集中加载区块时可能一次交来数千个起始区段，若不限时就会在渲染线程的一帧中遍历完毕。
 *
 * <p>每片至少要取出一定数量的条目，任何预算下都能推进。即使新任务到达的速度超过处理能力，每片仍能处理最低数量。
 * 队列自身不会丢弃条目，由所有者决定内容何时失效。
 *
 * <p>{@link #isEmpty()} 只回答当前时间片是否结束，其他 {@code ArrayDeque} 接口仍反映完整队列，
 * 这会打破 {@code Collection} 的常规约定。{@code size()}、迭代、{@code toString} 和批处理仍能看到所有条目，
 * 因此 {@code size()} 非零时 {@code isEmpty()} 也可能为真。查询实际内容请用 {@link #hasPendingWork()}，
 * 仅在控制时间片循环时使用 {@code isEmpty()}。此类不是线程安全的，只允许所有者线程一次执行一个时间片。
 */
public final class TimeSlicedWorkQueue<E> extends ArrayDeque<E> {
    private final long budgetNanos;
    private final int minimumPollsPerSlice;
    private final LongSupplier clock;
    private long sliceDeadline;
    private int pollsThisSlice;
    private boolean budgetHit;

    public TimeSlicedWorkQueue(long budgetNanos, int minimumPollsPerSlice, LongSupplier clock) {
        if (budgetNanos <= 0 || minimumPollsPerSlice <= 0) {
            throw new IllegalArgumentException("budget and minimum polls must be positive");
        }
        this.budgetNanos = budgetNanos;
        this.minimumPollsPerSlice = minimumPollsPerSlice;
        this.clock = clock;
    }

    /** 开启时间片，从此刻开始计时，并重置最低取出次数的计数。 */
    public void beginSlice() {
        sliceDeadline = clock.getAsLong() + budgetNanos;
        pollsThisSlice = 0;
        budgetHit = false;
    }

    /**
     * 没有剩余条目，或仍有条目但当前时间片已满足最低取出次数且预算耗尽时，返回真。
     */
    @Override
    public boolean isEmpty() {
        if (super.isEmpty()) {
            return true;
        }
        if (pollsThisSlice < minimumPollsPerSlice || clock.getAsLong() < sliceDeadline) {
            return false;
        }
        budgetHit = true;
        return true;
    }

    @Override
    public E poll() {
        E entry = super.poll();
        if (entry != null) {
            pollsThisSlice++;
        }
        return entry;
    }

    /** 清空队列，此后不再有任何因时间片结束而暂留的任务。 */
    @Override
    public void clear() {
        super.clear();
        budgetHit = false;
    }

    /** 忽略当前时间片预算，判断队列是否仍有条目。 */
    public boolean hasPendingWork() {
        return !super.isEmpty();
    }

    /** 判断当前时间片是否因预算耗尽而停止且仍有工作排队。 */
    public boolean budgetHit() {
        return budgetHit;
    }
}
