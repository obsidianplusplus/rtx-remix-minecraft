/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/** 确定客户端光照存储在发布线程安全快照时应采用的策略。 */
public final class ClientLightSnapshotPolicy {
    public static final String PROPERTY = "rtxremix.light.vanillaSnapshot";

    /** 会话启动时只读取一次开关，所有存储沿用同一策略。 */
    public static final boolean ALIAS_ALLOWED = aliasAllowedFrom(System.getProperty(PROPERTY));

    /** 一次光照变更通知中应执行的操作。 */
    public enum Decision {
        /** 沿用原版。区段变化时复制实时映射并通知区块提供者。 */
        VANILLA,
        /** 读者仍在访问实时映射，先发布独立副本再恢复原版流程。 */
        REPUBLISH_THEN_VANILLA,
        /** 直接发布实时映射，将相关通知记为省略的重建并跳过原版复制。 */
        ALIAS_LIVE_MAP
    }

    private final boolean aliasPermitted;
    private boolean liveMapPublished;

    /** 仅客户端世界的光照引擎可共享实时映射，集成服务端存在其他读取线程。 */
    public ClientLightSnapshotPolicy(boolean clientEngine, boolean aliasAllowed) {
        this.aliasPermitted = clientEngine && aliasAllowed;
    }

    /** 依据捕获开关和仍在执行的原版区段构建任务决定本轮通知方式。 */
    public Decision onNotifyChanges(boolean rtxCaptureOn, boolean vanillaBuildInFlight) {
        if (aliasPermitted && rtxCaptureOn && !vanillaBuildInFlight) {
            liveMapPublished = true;
            return Decision.ALIAS_LIVE_MAP;
        }
        return releaseLiveMap() ? Decision.REPUBLISH_THEN_VANILLA : Decision.VANILLA;
    }

    /** 将已发布的快照标记为独立副本，并返回先前是否共享了实时映射。 */
    public boolean releaseLiveMap() {
        boolean released = liveMapPublished;
        liveMapPublished = false;
        return released;
    }

    static boolean aliasAllowedFrom(String property) {
        return !Boolean.parseBoolean(property);
    }

    /** 启动时记录所选策略，便于从日志复现配置。 */
    public static String effectiveStateLine() {
        return ALIAS_ALLOWED
                ? "Client light snapshot: live map while RTX capture is on (" + PROPERTY + "=false)"
                : "Client light snapshot: vanilla per-pass clone (" + PROPERTY + "=true)";
    }
}
