/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.util;

/** 通过有界最大堆保留距离最近的 K 个候选项，避免对全部对象排序。 */
public final class ClosestKHeap<T> {

    private final double[] dist;
    private final Object[] items;
    private int capacity;
    private int size;
    private int overflow;

    public ClosestKHeap(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        this.dist = new double[capacity];
        this.items = new Object[capacity];
        this.capacity = capacity;
    }

    /** 清空并释放对象引用，防止跨帧持有旧世界的实体。 */
    public void clear() {
        for (int i = 0; i < size; i++) {
            items[i] = null;
        }
        size = 0;
        overflow = 0;
        capacity = dist.length;
    }

    /** 重置并将本轮容量限制为给定值。 */
    public void reset(int k) {
        clear();
        capacity = Math.max(1, Math.min(k, dist.length));
    }

    /** 堆未满或新对象距离小于当前最远距离时接受该对象。 */
    public void offer(T item, double distSq) {
        if (size < capacity) {
            // 从新增叶节点向上调整。
            int i = size++;
            while (i > 0) {
                int parent = (i - 1) >> 1;
                if (dist[parent] >= distSq) break;
                dist[i] = dist[parent];
                items[i] = items[parent];
                i = parent;
            }
            dist[i] = distSq;
            items[i] = item;
            return;
        }

        overflow++;
        if (distSq >= dist[0]) {
            return; // 距离大于或等于当前最远项时直接拒绝。
        }

        // 替换代表最远项的根节点并向下调整。
        int i = 0;
        int half = size >> 1;
        while (i < half) {
            int child = (i << 1) + 1;
            int right = child + 1;
            if (right < size && dist[right] > dist[child]) child = right;
            if (dist[child] <= distSq) break;
            dist[i] = dist[child];
            items[i] = items[child];
            i = child;
        }
        dist[i] = distSq;
        items[i] = item;
    }

    /** 当前保留的元素数。 */
    public int size() {
        return size;
    }

    /** 上次清空以来，超出容量限制的提交次数。 */
    public int overflowCount() {
        return overflow;
    }

    /** 按堆下标读取元素，内部顺序不是距离排序结果。 */
    @SuppressWarnings("unchecked")
    public T get(int index) {
        return (T) items[index];
    }
}
