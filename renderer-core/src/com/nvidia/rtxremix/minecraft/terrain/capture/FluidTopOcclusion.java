/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

/**
 * 使用不分配临时内存的洪泛搜索，判断被遮挡的液面能否在小范围水平邻域内连通到外露液面。
 */
final class FluidTopOcclusion {

    static final byte UNKNOWN = 0;
    static final byte BLOCKED = 1;
    static final byte CONNECTED = 2;
    static final byte EXPOSED = 3;

    @FunctionalInterface
    interface CellClassifier {
        byte classify(int xOffset, int zOffset);
    }

    enum Exposure {
        HIDDEN,
        EXPOSED
    }

    private FluidTopOcclusion() {}

    /**
     * 从已知连通的中心格向四个正交方向扩展，搜索到某格时才为其分类。若邻格外露即可提前结束，不必遍历剩余区域。
     */
    static Exposure classifyConnectedOrigin(int radius, int[] stack, CellClassifier classifier) {
        int width = radius * 2 + 1;
        int cellCount = width * width;
        if (radius < 0 || cellCount > Long.SIZE || stack.length < cellCount) {
            throw new IllegalArgumentException("Invalid fluid occlusion search storage");
        }

        int origin = radius * width + radius;
        long visited = 1L << origin;
        int stackSize = 0;
        stack[stackSize++] = origin;

        while (stackSize > 0) {
            int cell = stack[--stackSize];
            int x = cell % width;
            int z = cell / width;
            if (x > 0) {
                int next = cell - 1;
                if ((visited & (1L << next)) == 0) {
                    visited |= 1L << next;
                    byte classification = classifier.classify(x - radius - 1, z - radius);
                    if (classification == EXPOSED) return Exposure.EXPOSED;
                    if (classification == CONNECTED) stack[stackSize++] = next;
                }
            }
            if (x + 1 < width) {
                int next = cell + 1;
                if ((visited & (1L << next)) == 0) {
                    visited |= 1L << next;
                    byte classification = classifier.classify(x - radius + 1, z - radius);
                    if (classification == EXPOSED) return Exposure.EXPOSED;
                    if (classification == CONNECTED) stack[stackSize++] = next;
                }
            }
            if (z > 0) {
                int next = cell - width;
                if ((visited & (1L << next)) == 0) {
                    visited |= 1L << next;
                    byte classification = classifier.classify(x - radius, z - radius - 1);
                    if (classification == EXPOSED) return Exposure.EXPOSED;
                    if (classification == CONNECTED) stack[stackSize++] = next;
                }
            }
            if (z + 1 < width) {
                int next = cell + width;
                if ((visited & (1L << next)) == 0) {
                    visited |= 1L << next;
                    byte classification = classifier.classify(x - radius, z - radius + 1);
                    if (classification == EXPOSED) return Exposure.EXPOSED;
                    if (classification == CONNECTED) stack[stackSize++] = next;
                }
            }
        }

        return Exposure.HIDDEN;
    }
}
