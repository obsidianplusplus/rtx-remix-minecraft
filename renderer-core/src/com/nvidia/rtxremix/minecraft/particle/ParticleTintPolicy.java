/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

/** 将原版粒子的光照着色转换为适合路径追踪的顶点颜色。 */
public final class ParticleTintPolicy {

    /** 火焰烟雾的顶点灰度，使其在明亮地表上仍能保持烟灰色。 */
    public static final float SOOT_GREY = 0.04f;

    private ParticleTintPolicy() {}
}
