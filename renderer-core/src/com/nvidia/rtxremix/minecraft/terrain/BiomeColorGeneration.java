/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

/**
 * 记录草地和树叶颜色表的代次。生物群系的固定颜色取决于这些表，资源重载可能替换颜色表而保留同一批 {@code Biome} 实例，
 * 所以缓存颜色只在计算它的代次内有效。渲染线程设置任一颜色表时递增代次，区段构建线程负责读取。
 * 字段使用 volatile，读到新代次的线程也能看见代次递增前完成的写入。
 */
public final class BiomeColorGeneration {
    private static volatile int generation = 1;

    private BiomeColorGeneration() {
    }

    public static int current() {
        return generation;
    }

    /** 替换颜色表时调用，使所有已缓存的生物群系颜色失效。 */
    public static void invalidate() {
        generation++;
    }

    /**
     * 在生物群系上缓存原版已装箱的 {@link Integer} 颜色值，返回时不再分配内存。颜色值远超 JDK 的小整数缓存范围，
     * 曾因逐次查询装箱在单轮基准测试中分配 0.67 GB，是模组最大的分配来源。对象不可变，读者看到它时两个字段都已可见。
     */
    public static final class Cached {
        private final int generation;
        private final Integer color;

        public Cached(int generation, Integer color) {
            this.generation = generation;
            this.color = color;
        }

        public int generation() {
            return generation;
        }

        public Integer color() {
            return color;
        }

        public boolean isCurrent() {
            return generation == current();
        }
    }
}
