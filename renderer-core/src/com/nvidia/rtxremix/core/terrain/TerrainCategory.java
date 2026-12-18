/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.terrain;

/**
 * 各加载器共享的地形分类。
 *
 * <p>适配器报告原版渲染情况，渲染器核心据此决定场景中应保留哪些实例及其绘制方式。
 */
public final class TerrainCategory {
    public static final int SOLID = 0;
    public static final int CUTOUT = 1;
    public static final int TRANSLUCENT = 2;
    public static final int OVERLAY = 3;
    public static final int COUNT = 4;
    public static final int ALL_MASK = (1 << COUNT) - 1;

    private TerrainCategory() {
    }

    /**
     * 实心和镂空表面可以共用一个保留实例，因为完全不透明的实心纹素始终通过透明度测试。半透明与贴花表面仍需各自的实例状态。
     */
    public static int publicationCategory(int category) {
        return category == SOLID ? CUTOUT : category;
    }

    /**
     * 把发生变化的逻辑分类扩展为必须原子替换的一组原生资源。
     */
    public static int publicationMask(int changedMask) {
        int opaqueMask = (1 << SOLID) | (1 << CUTOUT);
        return (changedMask & opaqueMask) != 0
                ? changedMask | opaqueMask
                : changedMask;
    }
}
