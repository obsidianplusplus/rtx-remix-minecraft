/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.input;

/** 提供叠加界面捕获输入时所需的附加鼠标状态。 */
public interface RemixMouseAccess {
    /** Remix 接管输入时结束游戏正在处理的指针交互。 */
    void rtxremix$releaseActiveButton();
}
