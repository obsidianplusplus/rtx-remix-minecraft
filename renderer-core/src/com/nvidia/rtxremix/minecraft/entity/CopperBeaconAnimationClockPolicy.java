/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 从同步的整数世界刻还原平滑显示时间，使方块实体模型和对应光源使用同一时钟，避免二者出现子帧偏差。 */
public final class CopperBeaconAnimationClockPolicy {

    private static final long NANOS_PER_TICK = 50_000_000L;

    private static Object session;
    private static long worldTick = Long.MIN_VALUE;
    private static long tickStartNanos;

    private CopperBeaconAnimationClockPolicy() {}

    public static double sample(
            Object currentSession, long currentTick, float tickDelta, long nowNanos) {
        double vanillaFraction = clamp(
                Float.isFinite(tickDelta) ? tickDelta : 0.0f, 0.0, 1.0);
        if (session != currentSession || worldTick != currentTick) {
            session = currentSession;
            worldTick = currentTick;
            tickStartNanos = nowNanos - (long) (vanillaFraction * NANOS_PER_TICK);
        }

        double elapsedFraction = clamp(
                (nowNanos - tickStartNanos) / (double) NANOS_PER_TICK, 0.0, 1.0);
        return currentTick + Math.max(vanillaFraction, elapsedFraction);
    }

    public static void reset() {
        session = null;
        worldTick = Long.MIN_VALUE;
        tickStartNanos = 0L;
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
