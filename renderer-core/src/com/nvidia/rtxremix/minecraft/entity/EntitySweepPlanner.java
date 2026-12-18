/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.util.ClosestKHeap;

/** 对原版可见遍历遗漏的实体按距离筛选，复用候选堆。光源所有者优先，确保光源与发光实体一起出现。 */
public final class EntitySweepPlanner<T> {
    public static final int DEFAULT_MAX_ENTITIES = 256;

    private final int maxEntities;
    private final ClosestKHeap<T> heap;
    private boolean accepting;

    public EntitySweepPlanner(int maxEntities) {
        if (maxEntities < 1) {
            throw new IllegalArgumentException("maxEntities must be positive");
        }
        this.maxEntities = maxEntities;
        this.heap = new ClosestKHeap<T>(maxEntities);
    }

    /** 按画面内实体捕获后的剩余预算重置候选集合，返回能否继续接受画面外实体。 */
    public boolean begin(int visibleCaptureCount) {
        int budget = maxEntities - visibleCaptureCount;
        if (budget <= 0) {
            heap.clear();
            accepting = false;
            return false;
        }
        heap.reset(budget);
        accepting = true;
        return true;
    }

    public void offer(T candidate, double distanceSquared, double maxDistanceSquared,
                      boolean ownsLight) {
        if (accepting && admits(distanceSquared, maxDistanceSquared, ownsLight)) {
            heap.offer(candidate, priority(distanceSquared, ownsLight));
        }
    }

    public int size() {
        return heap.size();
    }

    public T get(int index) {
        return heap.get(index);
    }

    public int overflowCount() {
        return heap.overflowCount();
    }

    public void clear() {
        heap.clear();
        accepting = false;
    }

    public static boolean admits(
            double distanceSquared,
            double maxDistanceSquared,
            boolean ownsLight) {
        return ownsLight || distanceSquared <= maxDistanceSquared;
    }

    /** 排序值越小优先级越高。光源所有者优先于其他实体，每组内部均由近及远。 */
    public static double priority(double distanceSquared, boolean ownsLight) {
        return ownsLight ? -1.0 / (1.0 + distanceSquared) : distanceSquared;
    }
}
