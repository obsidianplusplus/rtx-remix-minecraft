/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

/** 限制交互播放中单帧的推进量。偶发渲染停顿转化为短时显示延迟，随后逐步追上，避免相机大幅跳跃。 */
final class PresentationClock {

    static final long NANOS_PER_MILLISECOND = 1_000_000L;
    static final long STALL_THRESHOLD_NANOS = 100L * NANOS_PER_MILLISECOND;
    static final long STALL_ADVANCE_NANOS = 50L * NANOS_PER_MILLISECOND;
    static final long MAX_LAG_NANOS = 250L * NANOS_PER_MILLISECOND;
    static final long MAX_STEP_NANOS = 100L * NANOS_PER_MILLISECOND;
    static final long HARD_GAP_NANOS = 1_000L * NANOS_PER_MILLISECOND;

    private long presentedNanos;
    private long targetNanos;
    private long droppedNanos;

    long advance(long rawDeltaNanos, long durationNanos) {
        long duration = Math.max(0L, durationNanos);
        if (presentedNanos >= duration) {
            presentedNanos = duration;
            targetNanos = duration;
            return presentedNanos;
        }

        long rawDelta = Math.max(0L, rawDeltaNanos);
        if (rawDelta >= HARD_GAP_NANOS) {
            discardLag();
            return presentedNanos;
        }

        targetNanos = Math.min(duration, saturatingAdd(targetNanos, rawDelta));
        long lag = targetNanos - presentedNanos;
        if (lag > MAX_LAG_NANOS) {
            long dropped = lag - MAX_LAG_NANOS;
            droppedNanos = saturatingAdd(droppedNanos, dropped);
            targetNanos = saturatingAdd(presentedNanos, MAX_LAG_NANOS);
            lag = MAX_LAG_NANOS;
        }

        long baseAdvance = rawDelta > STALL_THRESHOLD_NANOS
                ? STALL_ADVANCE_NANOS
                : rawDelta;
        long budget = Math.min(MAX_STEP_NANOS, catchUpBudget(baseAdvance));
        presentedNanos = Math.min(targetNanos, saturatingAdd(presentedNanos, Math.min(lag, budget)));
        if (presentedNanos >= duration) {
            presentedNanos = duration;
            targetNanos = duration;
        }
        return presentedNanos;
    }

    void reset(long positionNanos) {
        long position = Math.max(0L, positionNanos);
        presentedNanos = position;
        targetNanos = position;
        droppedNanos = 0L;
    }

    void discardLag() {
        targetNanos = presentedNanos;
    }

    long positionNanos() {
        return presentedNanos;
    }

    long lagNanos() {
        return Math.max(0L, targetNanos - presentedNanos);
    }

    long droppedNanos() {
        return droppedNanos;
    }

    private static long catchUpBudget(long baseAdvanceNanos) {
        // 用整数运算实现 1.25 倍速度，避免浮点漂移。
        return saturatingAdd(baseAdvanceNanos, baseAdvanceNanos / 4L);
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0L) {
            return left;
        }
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
