/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.input;

/** Remix 接管键盘时清除游戏中未结束的 F3 组合键状态。 */
public interface RemixKeyboardAccess {
    void rtxremix$resetDebugKeyState();
}
