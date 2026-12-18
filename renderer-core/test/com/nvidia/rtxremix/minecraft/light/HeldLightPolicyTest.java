/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 手持物品上的发光部件是否点燃的真值表。 */
class HeldLightPolicyTest {

    private static final boolean LOCAL = true;
    private static final boolean REMOTE = false;
    private static final boolean OFF = true;
    private static final boolean ON = false;
    private static final boolean FLAME = true;
    private static final boolean GLOW = false;
    private static final boolean UNDER = true;
    private static final boolean DRY = false;

    @Test
    void everythingBurnsByDefault() {
        assertTrue(HeldLightPolicy.isLit(LOCAL, ON, FLAME, DRY, false));
        assertTrue(HeldLightPolicy.isLit(LOCAL, ON, GLOW, DRY, false));
        assertTrue(HeldLightPolicy.isLit(REMOTE, ON, FLAME, DRY, false));
    }

    @Test
    void theSwitchPutsOutOnlyTheLocalPlayersHands() {
        assertFalse(HeldLightPolicy.isLit(LOCAL, OFF, FLAME, DRY, false));
        assertFalse(HeldLightPolicy.isLit(LOCAL, OFF, GLOW, DRY, false));
        // 开关状态不经网络发送，因此其他玩家手中的火把仍然燃烧。
        assertTrue(HeldLightPolicy.isLit(REMOTE, OFF, FLAME, DRY, false));
        assertTrue(HeldLightPolicy.isLit(REMOTE, OFF, GLOW, DRY, false));
    }

    @Test
    void waterPutsOutOpenFlamesInAnyHand() {
        assertFalse(HeldLightPolicy.isLit(LOCAL, ON, FLAME, UNDER, false));
        assertFalse(HeldLightPolicy.isLit(REMOTE, ON, FLAME, UNDER, false));
        // 发光方块没有明火，海晶灯继续发光。
        assertTrue(HeldLightPolicy.isLit(LOCAL, ON, GLOW, UNDER, false));
        assertTrue(HeldLightPolicy.isLit(REMOTE, ON, GLOW, UNDER, false));
    }

    @Test
    void allowingFlamesUnderwaterLiftsOnlyTheWaterRule() {
        assertTrue(HeldLightPolicy.isLit(LOCAL, ON, FLAME, UNDER, true));
        assertTrue(HeldLightPolicy.isLit(REMOTE, ON, FLAME, UNDER, true));
        assertFalse(HeldLightPolicy.isLit(LOCAL, OFF, FLAME, UNDER, true));
    }
}
