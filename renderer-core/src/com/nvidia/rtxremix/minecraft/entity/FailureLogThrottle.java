/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 持续出错时只记录首次异常堆栈并统计后续失败。捕获会逐对象逐帧重试，避免同一个问题反复刷屏。 */
final class FailureLogThrottle {

    /** 连续多少帧未发生错误后允许再次报告。 */
    static final int REARM_FRAMES = 300;

    private final Reporter reporter;
    private final String subject;
    private boolean logged;
    private int framesSinceFailure;
    private long unlogged;

    /** 指定捕获对象类别，作为本轮故障摘要的开头。 */
    FailureLogThrottle(Reporter reporter, String subject) {
        this.reporter = reporter;
        this.subject = subject;
    }

    /** 登记一次错误。若是本轮首次失败，则一并记录异常堆栈和发生错误的捕获或提交阶段。 */
    void noteFailure(String stage, String what, Object where, Exception e) {
        framesSinceFailure = 0;
        if (logged) {
            unlogged++;
            return;
        }
        logged = true;
        reporter.firstFailure(stage, what, where, REARM_FRAMES, e);
    }

    /** 推进帧时钟，本轮故障结束后恢复首次错误报告。 */
    void endFrame() {
        if (!logged || ++framesSinceFailure < REARM_FRAMES) {
            return;
        }
        logged = false;
        if (unlogged > 0) {
            reporter.episodeStopped(subject, unlogged);
            unlogged = 0;
        }
    }

    interface Reporter {
        void firstFailure(
                String stage, String what, Object where, int rearmFrames, Exception failure);

        void episodeStopped(String subject, long unlogged);
    }
}
