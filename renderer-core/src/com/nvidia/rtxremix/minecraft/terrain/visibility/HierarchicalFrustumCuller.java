/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 保留插入顺序，通过粗粒度单元格避免多余的逐条目视锥测试。
 *
 * <p>按条目最小坐标角所在的单元格分组，每格缓存其全部成员边界的并集。已索引几何体移动后，
 * 调用 {@link #rebucket} 按槽位重新分组。这样只需为每个移动条目读取一次边界，无需重新读取全部索引。
 */
public final class HierarchicalFrustumCuller<T> {
    /**
     * {@link BoxClassifier} 返回的分类值。
     *
     * <p>此处使用专属分类编号。JOML 的 {@code FrustumIntersection.intersectAab} 对外部盒返回将其剔除的平面索引，
     * 该非负索引可能与这里的内部标记冲突，因此基于 JOML 的分类器必须显式映射三种结果。
     */
    public static final int OUTSIDE = -1;
    public static final int INTERSECT = 0;
    public static final int INSIDE = 1;

    private static final int CELL_SIZE = 64;
    private static final int CELL_COORDINATE_BITS = 21;
    private static final int CELL_COORDINATE_MASK = (1 << CELL_COORDINATE_BITS) - 1;
    private static final int MIN_CELL_COORDINATE = -(1 << (CELL_COORDINATE_BITS - 1));
    private static final int MAX_CELL_COORDINATE = (1 << (CELL_COORDINATE_BITS - 1)) - 1;

    private final List<T> entries = new ArrayList<>();
    private final List<CellBounds> cells = new ArrayList<>();
    /** 先复用以前填充时留下的单元格，再按需创建新单元格。 */
    private final List<CellBounds> spareCells = new ArrayList<>();
    private final Long2IntOpenHashMap cellIndices = new Long2IntOpenHashMap();
    private int[] cellByEntry = new int[256];
    private int[] entryBySlot = new int[0];
    private int highestSlotUsed = -1;
    private byte[] classifications = new byte[64];
    private final double[] boundsScratch = new double[6];

    public HierarchicalFrustumCuller() {
        cellIndices.defaultReturnValue(-1);
    }

    /**
     * 清除所有条目和单元格记录，但保留数组与单元格对象，以便每次遍历都能重新填充而无需从头扩容。
     * 否则每次为一万个区段构建索引，都会留下三个数组扩容产生的副本和数百个单元格对象。
     */
    public void clear() {
        entries.clear();
        spareCells.addAll(cells);
        cells.clear();
        cellIndices.clear();
        if (highestSlotUsed >= 0) {
            Arrays.fill(entryBySlot, 0, highestSlotUsed + 1, -1);
            highestSlotUsed = -1;
        }
    }

    /**
     * 将条目索引到其最小坐标角所在的单元格。
     *
     * <p>若相同槽位已被索引，依照新边界重新分组已有条目，避免重复添加。区段原点改变后，图遍历会在新位置再次访问同一条目。
     * @param slot 条目在当前索引内唯一的非负标识。条目移动后，以此标识通过 {@link #rebucket} 报告变更
     * @throws IllegalStateException 槽位已由另一个条目占用时抛出
     */
    public void add(T entry, int slot,
                    double minX, double minY, double minZ,
                    double maxX, double maxY, double maxZ) {
        ensureSlotCapacity(slot + 1);
        int existing = entryBySlot[slot];
        if (existing >= 0) {
            if (entries.get(existing) != entry) {
                throw new IllegalStateException("Slot " + slot + " is indexed for a different entry");
            }
            moveEntry(existing, minX, minY, minZ, maxX, maxY, maxZ);
            return;
        }

        int cellIndex = cellFor(cellKeyOf(minX, minY, minZ), minX, minY, minZ, maxX, maxY, maxZ);
        cells.get(cellIndex).include(minX, minY, minZ, maxX, maxY, maxZ);

        int entryIndex = entries.size();
        ensureEntryCapacity(entryIndex + 1);
        cellByEntry[entryIndex] = cellIndex;
        entryBySlot[slot] = entryIndex;
        if (slot > highestSlotUsed) {
            highestSlotUsed = slot;
        }
        entries.add(entry);
    }

    /** 已索引的条目数量。 */
    public int size() {
        return entries.size();
    }

    /**
     * 重新读取 {@code slot} 对应条目的当前边界，将条目移入现在所在的单元格。
     *
     * <p>原单元格保留缓存边界。该范围仍能包含其余成员，分类结果依然保守。未索引的槽位不会参与输出，故可直接忽略。
     */
    public void rebucket(int slot, EntryBounds<? super T> currentBounds) {
        if (slot < 0 || slot >= entryBySlot.length) {
            return;
        }
        int entryIndex = entryBySlot[slot];
        if (entryIndex >= 0) {
            rebucketEntry(entryIndex, currentBounds);
        }
    }

    /** 调用方无法列出移动过的槽位时，重新为全部条目分组。 */
    public void rebucketAll(EntryBounds<? super T> currentBounds) {
        for (int i = 0; i < entries.size(); i++) {
            rebucketEntry(i, currentBounds);
        }
    }

    /**
     * 按插入顺序将可见条目逐一交给 {@code consumer}。
     *
     * <p>每个粗粒度单元格只由 {@code groupClassifier} 分类一次。{@link #INSIDE} 单元格的所有条目直接输出，
     * {@link #OUTSIDE} 单元格的条目全部跳过，只有 {@link #INTERSECT} 单元格的条目才会执行精确的 {@code entryTest}。
     *
     * <p>调用前必须同步已发生的全部移动。单元格缓存边界是其成员边界的超集，因此分类结果保守，可能包含多余条目。
     */
    public void forEachVisible(BoxClassifier groupClassifier,
                               Predicate<? super T> entryTest,
                               Consumer<? super T> consumer) {
        ensureClassificationCapacity(cells.size());
        for (int i = 0; i < cells.size(); i++) {
            CellBounds cell = cells.get(i);
            classifications[i] = (byte) groupClassifier.classify(
                    cell.minX, cell.minY, cell.minZ,
                    cell.maxX, cell.maxY, cell.maxZ);
        }

        for (int i = 0; i < entries.size(); i++) {
            T entry = entries.get(i);
            int classification = classifications[cellByEntry[i]];
            if (classification == INSIDE
                    || (classification == INTERSECT && entryTest.test(entry))) {
                consumer.accept(entry);
            }
        }
    }

    private void rebucketEntry(int entryIndex, EntryBounds<? super T> currentBounds) {
        double[] box = boundsScratch;
        currentBounds.read(entries.get(entryIndex), box);
        moveEntry(entryIndex, box[0], box[1], box[2], box[3], box[4], box[5]);
    }

    private void moveEntry(int entryIndex,
                           double minX, double minY, double minZ,
                           double maxX, double maxY, double maxZ) {
        long key = cellKeyOf(minX, minY, minZ);
        int cellIndex = cellByEntry[entryIndex];
        if (cells.get(cellIndex).key != key) {
            cellIndex = cellFor(key, minX, minY, minZ, maxX, maxY, maxZ);
            cellByEntry[entryIndex] = cellIndex;
        }
        cells.get(cellIndex).include(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private int cellFor(long key,
                        double minX, double minY, double minZ,
                        double maxX, double maxY, double maxZ) {
        int cellIndex = cellIndices.get(key);
        if (cellIndex < 0) {
            CellBounds cell;
            int spare = spareCells.size();
            if (spare > 0) {
                cell = spareCells.remove(spare - 1);
                cell.reset(key, minX, minY, minZ, maxX, maxY, maxZ);
            } else {
                cell = new CellBounds(key, minX, minY, minZ, maxX, maxY, maxZ);
            }
            cells.add(cell);
            cellIndex = cells.size() - 1;
            cellIndices.put(key, cellIndex);
        }
        return cellIndex;
    }

    private void ensureEntryCapacity(int required) {
        if (required <= cellByEntry.length) {
            return;
        }
        int[] replacement = new int[Math.max(required, cellByEntry.length * 2)];
        System.arraycopy(cellByEntry, 0, replacement, 0, entries.size());
        cellByEntry = replacement;
    }

    private void ensureSlotCapacity(int required) {
        if (required <= entryBySlot.length) {
            return;
        }
        int previousLength = entryBySlot.length;
        entryBySlot = Arrays.copyOf(entryBySlot, Math.max(required, Math.max(1024, previousLength * 2)));
        Arrays.fill(entryBySlot, previousLength, entryBySlot.length, -1);
    }

    private void ensureClassificationCapacity(int required) {
        if (required <= classifications.length) {
            return;
        }
        classifications = new byte[Math.max(required, classifications.length * 2)];
    }

    private static long cellKeyOf(double minX, double minY, double minZ) {
        return cellKey(cellCoordinate(minX), cellCoordinate(minY), cellCoordinate(minZ));
    }

    private static int cellCoordinate(double coordinate) {
        return Math.floorDiv((int) Math.floor(coordinate), CELL_SIZE);
    }

    private static long cellKey(int x, int y, int z) {
        if (x < MIN_CELL_COORDINATE || x > MAX_CELL_COORDINATE
                || y < MIN_CELL_COORDINATE || y > MAX_CELL_COORDINATE
                || z < MIN_CELL_COORDINATE || z > MAX_CELL_COORDINATE) {
            throw new IllegalArgumentException("Frustum cell coordinate outside supported world bounds");
        }
        return ((long) (x & CELL_COORDINATE_MASK) << (CELL_COORDINATE_BITS * 2))
                | ((long) (y & CELL_COORDINATE_MASK) << CELL_COORDINATE_BITS)
                | (z & CELL_COORDINATE_MASK);
    }

    @FunctionalInterface
    public interface BoxClassifier {
        int classify(double minX, double minY, double minZ,
                     double maxX, double maxY, double maxZ);
    }

    /** 读取条目在世界中的当前边界，避免为每个条目单独分配内存。 */
    @FunctionalInterface
    public interface EntryBounds<T> {
        /** 依次把 minX、minY、minZ、maxX、maxY、maxZ 写入 {@code out}。 */
        void read(T entry, double[] out);
    }

    private static final class CellBounds {
        private long key;
        private double minX;
        private double minY;
        private double minZ;
        private double maxX;
        private double maxY;
        private double maxZ;

        private CellBounds(long key,
                           double minX, double minY, double minZ,
                           double maxX, double maxY, double maxZ) {
            reset(key, minX, minY, minZ, maxX, maxY, maxZ);
        }

        private void reset(long key,
                           double minX, double minY, double minZ,
                           double maxX, double maxY, double maxZ) {
            this.key = key;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        private void include(double minX, double minY, double minZ,
                             double maxX, double maxY, double maxZ) {
            this.minX = Math.min(this.minX, minX);
            this.minY = Math.min(this.minY, minY);
            this.minZ = Math.min(this.minZ, minZ);
            this.maxX = Math.max(this.maxX, maxX);
            this.maxY = Math.max(this.maxY, maxY);
            this.maxZ = Math.max(this.maxZ, maxZ);
        }
    }
}
