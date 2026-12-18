/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import java.util.function.IntConsumer;

/**
 * 按原版已构建区段槽位原点变动的先后顺序记录移动。
 *
 * <p>槽位每次移动都会追加一条记录，同时递增单调序号。视锥索引记住上一次同步的序号，仅回放之后的移动。
 * 因此维护缓存单元格的精确边界时，只需读取移动过的槽位，不必读取每个已索引区段。环形存储重新定位时整面移动数千个槽位，
 * 而一个索引通常包含一万到两万个区段。
 *
 * <p>只允许渲染线程写入和回放日志。其他线程可以读取 {@link #sequence()}。序号的 volatile 写入同时发布槽位的新原点，
 * 因此读到某序号的线程也能看到该序号包含的全部移动。
 */
public final class ChunkSlotMoveLog {
    /** 容量足以在渲染距离为 32 时记录全部槽位的一次重新定位，不会发生环绕覆盖。 */
    public static final ChunkSlotMoveLog RENDER_THREAD = new ChunkSlotMoveLog(1 << 17);

    private final int[] slots;
    private final int mask;
    private volatile long sequence;

    ChunkSlotMoveLog(int capacity) {
        if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("capacity must be a power of two");
        }
        slots = new int[capacity];
        mask = capacity - 1;
    }

    /** 至今记录的移动总次数。 */
    public long sequence() {
        return sequence;
    }

    /** 记录 {@code slot} 已移动。仅渲染线程调用。 */
    public void record(int slot) {
        long current = sequence;
        slots[(int) (current & mask)] = slot;
        sequence = current + 1;
    }

    /**
     * 回放序号位于 {@code [from, to)} 的移动。
     * @return 范围超过日志容量时返回 false。此时部分移动记录已被覆盖，调用方须重新同步全部索引条目
     */
    public boolean replay(long from, long to, IntConsumer movedSlot) {
        if (to - from > slots.length) {
            return false;
        }
        for (long position = from; position < to; position++) {
            movedSlot.accept(slots[(int) (position & mask)]);
        }
        return true;
    }
}
