/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

/**
 * 将渲染距离换算为配置层强度，在 2 区块配置与 {@code rtx.conf} 的 32 区块基线之间混合。
 * 手动模式（{@code /rtx viewdistance auto off}）下强度始终为零，保持 32 区块基线。
 */
public final class ViewDistanceFade {

    static final int MIN_RENDER_DISTANCE_CHUNKS = 2;
    static final int MAX_RENDER_DISTANCE_CHUNKS = 32;

    // 所有渲染距离都保留 70% 到 80% 的渐隐区间。
    private static final float FADE_MIN_RATIO = 0.7f;
    private static final float FADE_MAX_RATIO = 0.8f;

    // 两组端点需分别与 packaging/rtx.conf 和 confs/view_distance.conf 保持一致。
    static final float RESTORE_FADE_MIN = computeFadeMin(MAX_RENDER_DISTANCE_CHUNKS);
    static final float RESTORE_FADE_MAX = computeFadeMax(MAX_RENDER_DISTANCE_CHUNKS);
    static final float LAYER_FADE_MIN = computeFadeMin(MIN_RENDER_DISTANCE_CHUNKS);
    static final float LAYER_FADE_MAX = computeFadeMax(MIN_RENDER_DISTANCE_CHUNKS);

    private boolean auto = true;
    private float displayedFadeMin = RESTORE_FADE_MIN;
    private float displayedFadeMax = RESTORE_FADE_MAX;

    static float computeFadeMin(int renderDistanceChunks) {
        return renderDistanceChunks * 16 * FADE_MIN_RATIO;
    }

    static float computeFadeMax(int renderDistanceChunks) {
        return renderDistanceChunks * 16 * FADE_MAX_RATIO;
    }

    /**
     * 计算 2 区块端点相对于 32 区块基线的强度。两个端点都与区块距离线性相关，
     * 因而一次混合就能还原原版各档渲染距离的渐隐区间。
     */
    public float layerStrength(int renderDistanceChunks) {
        if (!auto) {
            displayedFadeMin = RESTORE_FADE_MIN;
            displayedFadeMax = RESTORE_FADE_MAX;
            return 0.0f;
        }
        int clamped = Math.max(
                MIN_RENDER_DISTANCE_CHUNKS,
                Math.min(MAX_RENDER_DISTANCE_CHUNKS, renderDistanceChunks));
        displayedFadeMin = computeFadeMin(clamped);
        displayedFadeMax = computeFadeMax(clamped);
        return (float) (MAX_RENDER_DISTANCE_CHUNKS - clamped)
                / (MAX_RENDER_DISTANCE_CHUNKS - MIN_RENDER_DISTANCE_CHUNKS);
    }

    public boolean isAuto() {
        return auto;
    }

    public void setAuto(boolean auto) {
        this.auto = auto;
    }

    public String describe() {
        return (auto ? "自动（跟随渲染距离）" : "手动（默认 32 个区块）")
            + "，渐隐范围 " + Math.round(displayedFadeMin) + " 至 " + Math.round(displayedFadeMax) + " 格";
    }
}
