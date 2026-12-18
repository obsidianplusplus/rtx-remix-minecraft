/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/** 进入世界时短暂保留原版地形加载画面，遮蔽初次网格、管线和加速结构构建造成的卡顿，等待时间有上限。 */
public final class JoinBurstHold {
    public static final String PROPERTY = "rtxremix.joinHold";
    /** 启动时只读取一次开关，同一会话的各次进入操作使用相同设置。 */
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty(PROPERTY, "true"));

    /** 帧耗时达到此阈值即视为仍处于加载高峰。 */
    static final long SLOW_FRAME_NANOS = 100_000_000L;
    /** 连续达到指定数量的流畅帧后结束等待。 */
    static final int SETTLE_STREAK = 8;
    /** 原版准备关闭画面后允许额外保留的最长时间。 */
    static final long MAX_HOLD_NANOS = 6_000_000_000L;

    private final boolean enabled;
    private final Observer observer;
    private boolean holding;
    private long holdStartNanos;
    private long lastFrameNanos;
    private int fastStreak;

    public JoinBurstHold(boolean enabled) {
        this(enabled, Observer.NONE);
    }

    public JoinBurstHold(boolean enabled, Observer observer) {
        this.enabled = enabled;
        this.observer = observer;
    }

    /** 原版请求关闭时，以给定的纳秒时间开始等待。 */
    public void begin(long nowNanos) {
        if (!enabled) {
            return;
        }
        holding = true;
        holdStartNanos = nowNanos;
        lastFrameNanos = 0L;
        fastStreak = 0;
    }

    /** 记录一帧结束时的时间和本帧耗时。 */
    public void onFrame(long nowNanos) {
        if (!holding) {
            return;
        }
        if (lastFrameNanos != 0L) {
            fastStreak = nowNanos - lastFrameNanos < SLOW_FRAME_NANOS ? fastStreak + 1 : 0;
            if (fastStreak >= SETTLE_STREAK) {
                holding = false;
                observer.onSettled(
                        (nowNanos - holdStartNanos) / 1_000_000L,
                        SETTLE_STREAK,
                        SLOW_FRAME_NANOS / 1_000_000L);
            }
        }
        lastFrameNanos = nowNanos;
    }

    /** 判断本次关闭请求。返回真表示取消关闭，继续保留加载画面。 */
    public boolean keepScreen(long nowNanos) {
        if (holding && nowNanos - holdStartNanos >= MAX_HOLD_NANOS) {
            holding = false;
            observer.onTimedOut(MAX_HOLD_NANOS / 1_000_000_000L);
        }
        return holding;
    }

    public interface Observer {
        Observer NONE = new Observer() {
            @Override
            public void onSettled(long elapsedMs, int frameCount, long thresholdMs) {}

            @Override
            public void onTimedOut(long maximumSeconds) {}
        };

        void onSettled(long elapsedMs, int frameCount, long thresholdMs);

        void onTimedOut(long maximumSeconds);
    }
}
