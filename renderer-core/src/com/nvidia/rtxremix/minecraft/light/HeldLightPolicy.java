/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

/**
 * 统一判定手持物是否发光，涵盖信标光束以及火把的火焰、烟雾、光源和纹理自发光。
 * 手持光源快捷键只改变当前玩家的客户端状态，不发送网络包，也不影响其他人的手持物。
 *
 * <p>持有者潜入水下时，默认熄灭明火。浸水状态由游戏同步，因此这条规则适用于每个持有者。
 * 允许水下明火时只解除浸水限制。所有效果共用同一个结果，避免熄灭的火把仍冒烟或发光。
 */
public final class HeldLightPolicy {

    public static final boolean DEFAULT_FLAMES_ALLOWED_UNDERWATER = false;

    private static boolean localHeldLightsOff = false;
    private static boolean flamesAllowedUnderwater = DEFAULT_FLAMES_ALLOWED_UNDERWATER;

    private HeldLightPolicy() {}

    /** 本地开关影响玩家双手的所有光源。水下熄灭规则仅影响任意持有者手中的明火。 */
    public static boolean isLit(boolean localPlayer, boolean heldLightsOff,
                                boolean openFlame, boolean submerged,
                                boolean flamesAllowedUnderwater) {
        if (localPlayer && heldLightsOff) return false;
        return !(openFlame && submerged && !flamesAllowedUnderwater);
    }

    public static boolean isLocalHeldLightsOff() {
        return localHeldLightsOff;
    }

    /** 切换本地玩家的手持光源，返回切换后的熄灭状态。 */
    public static boolean toggleLocalHeldLights() {
        localHeldLightsOff = !localHeldLightsOff;
        return localHeldLightsOff;
    }

    public static boolean areFlamesAllowedUnderwater() {
        return flamesAllowedUnderwater;
    }

    public static void setFlamesAllowedUnderwater(boolean allowed) {
        flamesAllowedUnderwater = allowed;
    }
}
