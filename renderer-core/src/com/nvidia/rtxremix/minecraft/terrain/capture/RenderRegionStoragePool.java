/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 复用渲染区域快照复制方块状态时使用的 {@code long[]} 数组。原版每安排一次重建，就要在渲染线程为至多九个区块的全部区段拍摄快照。
 * 区域只存活到重建任务结束，因此这些数组曾是区块加载期间渲染线程最大的垃圾来源。复制快照时（{@link #copying}）从池中取数组，
 * 重建任务不再使用该区域后归还。
 *
 * <p>按数组精确长度分组。池容量有上限，避免突发重建将内存占用维持到整个会话结束，超出上限的数组交给垃圾回收器。
 */
public final class RenderRegionStoragePool {
    /** 常用数组含 256 至 512 个 long，按此长度估算约占 12 MiB。 */
    private static final int MAX_POOLED = 4096;

    private static final ConcurrentHashMap<Integer, Stack> BY_LENGTH = new ConcurrentHashMap<>();
    private static final AtomicInteger pooled = new AtomicInteger();
    private static final ThreadLocal<Boolean> COPYING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private RenderRegionStoragePool() {
    }

    /** 当前线程正在复制区域快照时为真，复制操作将从池中取数组。 */
    public static boolean copying() {
        return COPYING.get();
    }

    public static void beginCopying() {
        COPYING.set(Boolean.TRUE);
    }

    public static void endCopying() {
        COPYING.set(Boolean.FALSE);
    }

    /** 返回恰含 {@code length} 个 long 的复用数组或新数组，不保证原有内容。 */
    public static long[] acquire(int length) {
        Stack stack = BY_LENGTH.get(length);
        if (stack != null) {
            long[] array = stack.pop();
            if (array != null) {
                pooled.decrementAndGet();
                return array;
            }
        }
        return new long[length];
    }

    /** 归还不再有任何读者能够访问的数组。 */
    public static void release(long[] array) {
        if (pooled.get() >= MAX_POOLED) {
            return;
        }
        pooled.incrementAndGet();
        BY_LENGTH.computeIfAbsent(array.length, length -> new Stack()).push(array);
    }

    /**
     * 带锁的数组栈。并发队列每次归还都会分配节点，而渲染线程回收的每个区域中每个区段都会经过这里。
     * 持锁时间只有几条指令，取用和归还也很少同时发生。
     */
    private static final class Stack {
        private long[][] items = new long[64][];
        private int size;

        synchronized void push(long[] array) {
            if (size == items.length) {
                items = Arrays.copyOf(items, size * 2);
            }
            items[size++] = array;
        }

        synchronized long[] pop() {
            if (size == 0) {
                return null;
            }
            long[] array = items[--size];
            items[size] = null;
            return array;
        }
    }

    /** 当前持有的数组数量，供诊断使用。 */
    public static int pooledCount() {
        return pooled.get();
    }
}
