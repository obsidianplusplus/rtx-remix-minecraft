/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

/** 以 60 赫兹推进的确定性虚拟时钟。每个渲染帧推进一步，由帧序号换算为整数毫秒，避免反复取整积累误差。 */
final class FixedStepClock {

    static final int RATE_HZ = 60;
    private static final long MILLISECONDS_PER_SECOND = 1_000L;

    private long anchorMs;
    private long frameIndex;
    private long positionMs;

    long advance(long durationMs) {
        long duration = Math.max(0L, durationMs);
        if (positionMs >= duration) {
            positionMs = duration;
            return positionMs;
        }

        frameIndex = saturatingAdd(frameIndex, 1L);
        positionMs = Math.min(duration, saturatingAdd(anchorMs, timeMsForFrame(frameIndex)));
        return positionMs;
    }

    void reset(long positionMs) {
        long position = Math.max(0L, positionMs);
        anchorMs = position;
        frameIndex = 0L;
        this.positionMs = position;
    }

    long positionMs() {
        return positionMs;
    }

    long frameIndex() {
        return frameIndex;
    }

    static long timeMsForFrame(long frameIndex) {
        long frame = Math.max(0L, frameIndex);
        long wholeSeconds = frame / RATE_HZ;
        long remainderFrames = frame % RATE_HZ;
        long wholeMilliseconds = saturatingMultiply(wholeSeconds, MILLISECONDS_PER_SECOND);
        long remainderMilliseconds = (
                remainderFrames * MILLISECONDS_PER_SECOND + RATE_HZ / 2L
        ) / RATE_HZ;
        return saturatingAdd(wholeMilliseconds, remainderMilliseconds);
    }

    private static long saturatingMultiply(long value, long multiplier) {
        if (value <= 0L || multiplier <= 0L) {
            return 0L;
        }
        if (value > Long.MAX_VALUE / multiplier) {
            return Long.MAX_VALUE;
        }
        return value * multiplier;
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
