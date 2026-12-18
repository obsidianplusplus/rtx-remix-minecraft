/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

/**
 * 标记自行管理物品光照的方块。通常手持或掉落的发光方块物品会先匹配方块光源规则，
 * 找不到时按方块亮度创建全向球形光源。实现此接口的方块须跳过这两条路径，
 * 自行决定是否发光以及如何发光。
 *
 * <p>例如手持铜信标会生成指向明确、适合近距离观看的光束，掉落时没有明确的朝向，故保持熄灭。
 * 默认球形光源没有光锥约束，若保留灯塔在世界中的辐亮度，会把强光投向所有方向。
 */
public interface OverridesItemLight {
}
