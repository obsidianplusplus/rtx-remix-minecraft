/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import net.minecraft.network.chat.Component;

/** 将玩家名称的文本组件缓存到玩家对象，避免每帧重复构造。 */
public interface PlayerNameText {
    Component rtxremix$nameText();
}
