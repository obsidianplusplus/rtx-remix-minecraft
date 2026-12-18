/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.benchmark;

import com.nvidia.rtxremix.minecraft.camera.StillShot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 按顺序执行整组静态镜头，逐个应用姿态、等待画面稳定并截图。 */
final class StillShotSession {

    /** 单个镜头各阶段使用的帧数预算。 */
    static final class Settle {
        static final Settle DEFAULT = new Settle(600, 60, 3600);

        private final int minFrames;
        private final int quietFrames;
        private final int maxFrames;

        Settle(int minFrames, int quietFrames, int maxFrames) {
            if (minFrames < 0 || quietFrames < 0 || maxFrames < 1) {
                throw new IllegalArgumentException("settle frame counts must be non-negative and max positive");
            }
            if (maxFrames < minFrames) {
                throw new IllegalArgumentException("maxFrames must be at least minFrames");
            }
            this.minFrames = minFrames;
            this.quietFrames = quietFrames;
            this.maxFrames = maxFrames;
        }

        int minFrames() { return minFrames; }
        int quietFrames() { return quietFrames; }
        int maxFrames() { return maxFrames; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Settle)) return false;
            Settle settle = (Settle) other;
            return minFrames == settle.minFrames
                    && quietFrames == settle.quietFrames
                    && maxFrames == settle.maxFrames;
        }

        @Override
        public int hashCode() {
            int result = minFrames;
            result = 31 * result + quietFrames;
            return 31 * result + maxFrames;
        }
    }

    private final List<StillShot> shots;
    private final Settle settle;
    private int index;
    private boolean applied;
    private int framesSinceApply;
    private int quietRun;

    StillShotSession(List<StillShot> shots, Settle settle) {
        if (shots.isEmpty()) {
            throw new IllegalArgumentException("a still shot session needs at least one shot");
        }
        this.shots = Collections.unmodifiableList(new ArrayList<>(shots));
        this.settle = Objects.requireNonNull(settle, "settle");
    }

    /** 正在等待画面稳定的镜头，全部完成后为空。 */
    StillShot current() {
        return index < shots.size() ? shots.get(index) : null;
    }

    int capturedCount() {
        return index;
    }

    int totalCount() {
        return shots.size();
    }

    boolean isDone() {
        return index >= shots.size();
    }

    /** 当前镜头是否还需要首次应用姿态。 */
    boolean needsApply() {
        return !isDone() && !applied;
    }

    void markApplied() {
        applied = true;
        framesSinceApply = 0;
        quietRun = 0;
    }

    /** 记录当前镜头已渲染的一帧，并更新稳定等待进度。 */
    boolean onFrameEnd(boolean loadScreenUp, boolean terrainIdle) {
        if (isDone() || !applied || loadScreenUp) {
            return false;
        }
        framesSinceApply++;
        quietRun = terrainIdle ? quietRun + 1 : 0;
        return shouldCapture(framesSinceApply, quietRun, settle);
    }

    /** 完成截图后切换到下一个镜头。 */
    void advance() {
        index++;
        applied = false;
        framesSinceApply = 0;
        quietRun = 0;
    }

    int framesSinceApply() {
        return framesSinceApply;
    }

    static boolean shouldCapture(int framesSinceApply, int quietRun, Settle settle) {
        if (framesSinceApply >= settle.maxFrames()) {
            return true;
        }
        return framesSinceApply >= settle.minFrames() && quietRun >= settle.quietFrames();
    }
}
