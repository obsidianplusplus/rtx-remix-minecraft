/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 由加载器渲染层和实际物品类型共同确定的表面材质。 */
public enum EntitySurfaceMode {
    OPAQUE,
    CUTOUT,
    TRANSLUCENT,
    EMISSIVE,
    /** 使用透明度测试并自发光，使信标光束的核心透过玻璃时仍然可见。 */
    EMISSIVE_CUTOUT,
    GLASS,
    /** 已熄灭的手持物仍使用方块图集裁切材质，但关闭自发光。 */
    DOUSED,
    /** 普通冰使用带粗糙度的透明混合材质，独立于两类折射玻璃。 */
    ICE,
    /** 仅用于缩小后的第一人称染色玻璃及玻璃板，独立缓存其网格和材质。 */
    VIEW_MODEL_STAINED_GLASS
}
