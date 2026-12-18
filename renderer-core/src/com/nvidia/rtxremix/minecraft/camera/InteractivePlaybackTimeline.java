/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import java.util.Objects;

/** 管理交互式播放的两种时钟，统一处理重新定位和诊断。控制器仅在可用的世界渲染帧提供原始时间差。 */
final class InteractivePlaybackTimeline {

    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    private final PresentationClock timeClock = new PresentationClock();
    private final FixedStepClock fixedClock = new FixedStepClock();

    private CameraPlaybackMode mode = CameraPlaybackMode.TIME;
    private boolean anchorPending = true;
    private boolean lastFrameReanchored;
    private long lastRawFrameNanos;
    private long lastAdvanceNanos;

    void start(CameraPlaybackMode mode, long positionMs) {
        this.mode = Objects.requireNonNull(mode, "mode");
        reset(positionMs);
    }

    void resetToDefault(long positionMs) {
        mode = CameraPlaybackMode.TIME;
        reset(positionMs);
    }

    void reset(long positionMs) {
        long position = Math.max(0L, positionMs);
        timeClock.reset(millisecondsToNanos(position));
        fixedClock.reset(position);
        anchorPending = true;
        lastFrameReanchored = false;
        resetDiagnostics();
    }

    /** 暂停推进并按需清除上一帧诊断。始终丢弃时间时钟的积压量，避免恢复播放或重新进入世界时发生跳跃。 */
    void reanchor(boolean clearDiagnostics) {
        timeClock.discardLag();
        anchorPending = true;
        lastFrameReanchored = false;
        if (clearDiagnostics) {
            resetDiagnostics();
        }
    }

    long advanceFrame(long rawFrameNanos, long durationMs) {
        long duration = Math.max(0L, durationMs);
        long rawFrame = Math.max(0L, rawFrameNanos);

        if (anchorPending) {
            anchorPending = false;
            resetDiagnostics();
            lastFrameReanchored = true;
            return positionMs(duration);
        }

        lastFrameReanchored = false;
        long beforeNanos;
        long afterNanos;
        if (mode == CameraPlaybackMode.FIXED_60) {
            long beforeMs = fixedClock.positionMs();
            long afterMs = fixedClock.advance(duration);
            beforeNanos = millisecondsToNanos(beforeMs);
            afterNanos = millisecondsToNanos(afterMs);
        } else {
            beforeNanos = timeClock.positionNanos();
            afterNanos = timeClock.advance(rawFrame, millisecondsToNanos(duration));
            lastFrameReanchored = isRendererSuspensionGap(rawFrame);
        }

        lastRawFrameNanos = rawFrame;
        lastAdvanceNanos = Math.max(0L, afterNanos - beforeNanos);
        return positionMs(duration);
    }

    CameraPlaybackMode mode() {
        return mode;
    }

    long positionMs(long durationMs) {
        long position = mode == CameraPlaybackMode.FIXED_60
                ? fixedClock.positionMs()
                : timeClock.positionNanos() / NANOS_PER_MILLISECOND;
        return Math.min(Math.max(0L, durationMs), position);
    }

    long lastRawFrameNanos() {
        return lastRawFrameNanos;
    }

    long lastAdvanceNanos() {
        return lastAdvanceNanos;
    }

    long smoothingLagNanos() {
        return mode == CameraPlaybackMode.TIME ? timeClock.lagNanos() : 0L;
    }

    boolean lastFrameReanchored() {
        return lastFrameReanchored;
    }

    static boolean isRendererSuspensionGap(long rawFrameNanos) {
        return rawFrameNanos >= PresentationClock.HARD_GAP_NANOS;
    }

    private void resetDiagnostics() {
        lastRawFrameNanos = 0L;
        lastAdvanceNanos = 0L;
    }

    private static long millisecondsToNanos(long milliseconds) {
        if (milliseconds <= 0L) {
            return 0L;
        }
        if (milliseconds > Long.MAX_VALUE / NANOS_PER_MILLISECOND) {
            return Long.MAX_VALUE;
        }
        return milliseconds * NANOS_PER_MILLISECOND;
    }
}
