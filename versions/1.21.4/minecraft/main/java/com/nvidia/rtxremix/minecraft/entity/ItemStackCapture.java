/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import net.minecraft.world.item.ItemStack;

/** 将模型解析时的物品保留至绘制阶段。每次绘制中只有第一层模型能领取火焰和烟雾。 */
public interface ItemStackCapture {
    ThreadLocal<ItemStackCapture> CURRENT = new ThreadLocal<>();
    void rtxremix$rememberItem(ItemStack stack, boolean held);
    ItemStack rtxremix$claimEffects();
}
