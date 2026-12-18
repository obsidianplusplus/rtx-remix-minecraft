/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerLightSnapshotTest {

    /** 模拟引擎可访问的列和区段高度范围。范围较小，便于反复发生移除操作。 */
    private static final int COLUMNS = 10;
    private static final int HEIGHT = 6;
    private static final int MIN_SECTION = -2;

    @Test
    void viewsReadExactlyWhatAFullCloneWouldAcrossManyPasses() {
        Random random = new Random(0x11);
        ServerLightSnapshot snapshot = new ServerLightSnapshot();
        Long2ObjectOpenHashMap<DataLayer> live = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap liveColumns = new Long2IntOpenHashMap();
        liveColumns.defaultReturnValue(MIN_SECTION);
        LongOpenHashSet dirty = new LongOpenHashSet();
        List<ServerLightSnapshot.Published> views = new ArrayList<>();
        List<Long2ObjectOpenHashMap<DataLayer>> clones = new ArrayList<>();
        List<Long2IntOpenHashMap> columnClones = new ArrayList<>();

        for (int pass = 0; pass < 400; pass++) {
            liveColumns.defaultReturnValue(MIN_SECTION - pass / 7);
            // 让每种规模都执行足够多轮，确保层多次合并并触发基础数据重建。
            int operations = pass < 20 ? 60 : 1 + random.nextInt(12);
            for (int i = 0; i < operations; i++) {
                int x = random.nextInt(COLUMNS);
                int z = random.nextInt(COLUMNS);
                int y = random.nextInt(HEIGHT);
                long section = SectionPos.asLong(x, y, z);
                if (random.nextInt(10) < 2 && live.containsKey(section)) {
                    live.remove(section);
                } else {
                    // 引擎在发布后首次写入前复制数组，因此从快照看，变化的区段对应新的数组实例。
                    live.put(section, new DataLayer(new byte[2048]));
                }
                dirty.add(section);
                updateColumn(live, liveColumns, x, z);
            }
            if (dirty.isEmpty()) {
                continue;
            }
            views.add(snapshot.publish(live, liveColumns, dirty));
            dirty.clear();
            clones.add(live.clone());
            columnClones.add(liveColumns.clone());
        }

        for (int i = 0; i < views.size(); i++) {
            Long2ObjectOpenHashMap<DataLayer> view = views.get(i).sections();
            Long2ObjectOpenHashMap<DataLayer> expected = clones.get(i);
            Long2IntOpenHashMap columns = views.get(i).columns();
            Long2IntOpenHashMap expectedColumns = columnClones.get(i);
            assertEquals(expected.size(), view.size(), "size of publish " + i);
            assertEquals(expectedColumns.size(), columns.size(), "column count of publish " + i);
            assertEquals(expectedColumns.defaultReturnValue(), columns.defaultReturnValue(), "minimum section of publish " + i);
            for (int x = 0; x < COLUMNS; x++) {
                for (int z = 0; z < COLUMNS; z++) {
                    long column = SectionPos.asLong(x, 0, z);
                    assertEquals(expectedColumns.get(column), columns.get(column), "column " + x + "," + z + " of publish " + i);
                    assertEquals(expectedColumns.containsKey(column), columns.containsKey(column));
                    for (int y = 0; y < HEIGHT; y++) {
                        long section = SectionPos.asLong(x, y, z);
                        assertSame(expected.get(section), view.get(section), "section " + section + " of publish " + i);
                        assertEquals(expected.containsKey(section), view.containsKey(section));
                    }
                }
            }
        }
    }

    @Test
    void lowerSectionCanChangeTheMinimumWithoutMutatingPublishedData() {
        ServerLightSnapshot snapshot = new ServerLightSnapshot();
        Long2ObjectOpenHashMap<DataLayer> live = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap columns = new Long2IntOpenHashMap();
        columns.defaultReturnValue(6);
        long highSection = SectionPos.asLong(0, 6, 0);
        long column = SectionPos.getZeroNode(highSection);
        long missing = SectionPos.asLong(1, 0, 1);
        live.put(highSection, new DataLayer(new byte[2048]));
        columns.put(column, 7);
        ServerLightSnapshot.Published high = snapshot.publish(live, columns, LongOpenHashSet.of(highSection));

        long lowerSection = SectionPos.asLong(0, -5, 0);
        live.put(lowerSection, new DataLayer(new byte[2048]));
        // 在 notifyChanges 发布之前，SkyLightStorage.onLoadSection 会同时更新这两项。
        columns.defaultReturnValue(-5);
        ServerLightSnapshot.Published lower = snapshot.publish(live, columns, LongOpenHashSet.of(lowerSection));

        assertEquals(7, lower.columns().get(column));
        assertEquals(-5, lower.columns().get(missing));
        assertEquals(-5, lower.columns().defaultReturnValue());
        assertEquals(6, high.columns().get(missing));
        assertEquals(6, high.columns().defaultReturnValue());
    }

    @Test
    void changedMinimumAppliesToMissingAndRemovedColumnsButNotStoredHeights() {
        ServerLightSnapshot snapshot = new ServerLightSnapshot();
        Long2ObjectOpenHashMap<DataLayer> live = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap columns = new Long2IntOpenHashMap();
        columns.defaultReturnValue(6);
        long keptSection = SectionPos.asLong(0, 5, 0);
        long removedSection = SectionPos.asLong(1, 6, 0);
        long keptColumn = SectionPos.getZeroNode(keptSection);
        long removedColumn = SectionPos.getZeroNode(removedSection);
        long missing = SectionPos.asLong(2, 0, 0);
        live.put(keptSection, new DataLayer(new byte[2048]));
        live.put(removedSection, new DataLayer(new byte[2048]));
        columns.put(keptColumn, 6);
        columns.put(removedColumn, 7);
        ServerLightSnapshot.Published earlier = snapshot.publish(live, columns,
                LongOpenHashSet.of(keptSection, removedSection));

        live.remove(removedSection);
        columns.remove(removedColumn);
        columns.defaultReturnValue(-5);
        ServerLightSnapshot.Published later = snapshot.publish(live, columns, LongOpenHashSet.of(removedSection));

        assertEquals(6, later.columns().get(keptColumn));
        assertTrue(later.columns().containsKey(keptColumn));
        assertEquals(-5, later.columns().get(removedColumn));
        assertFalse(later.columns().containsKey(removedColumn));
        assertEquals(-5, later.columns().get(missing));
        later.columns().defaultReturnValue(-5);
        assertThrows(UnsupportedOperationException.class, () -> later.columns().defaultReturnValue(6));
        assertEquals(6, earlier.columns().get(missing));
        assertEquals(7, earlier.columns().get(removedColumn));
    }

    @Test
    void blockLightPublishesNoColumnView() {
        ServerLightSnapshot snapshot = new ServerLightSnapshot();
        Long2ObjectOpenHashMap<DataLayer> live = new Long2ObjectOpenHashMap<>();
        LongOpenHashSet dirty = new LongOpenHashSet();
        live.put(7L, new DataLayer(new byte[2048]));
        dirty.add(7L);
        ServerLightSnapshot.Published published = snapshot.publish(live, null, dirty);
        assertSame(live.get(7L), published.sections().get(7L));
        assertEquals(null, published.columns());
    }

    @Test
    void publishedViewsRejectMutationAndEnumeration() {
        ServerLightSnapshot snapshot = new ServerLightSnapshot();
        Long2ObjectOpenHashMap<DataLayer> live = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap liveColumns = new Long2IntOpenHashMap();
        liveColumns.defaultReturnValue(MIN_SECTION);
        LongOpenHashSet dirty = new LongOpenHashSet();
        live.put(7L, new DataLayer(new byte[2048]));
        liveColumns.put(SectionPos.getZeroNode(7L), 1);
        dirty.add(7L);
        ServerLightSnapshot.Published published = snapshot.publish(live, liveColumns, dirty);
        Long2ObjectOpenHashMap<DataLayer> view = published.sections();
        Long2IntOpenHashMap columns = published.columns();

        assertThrows(UnsupportedOperationException.class, () -> view.put(8L, new DataLayer(new byte[2048])));
        assertThrows(UnsupportedOperationException.class, () -> view.remove(7L));
        assertThrows(UnsupportedOperationException.class, view::clear);
        assertThrows(UnsupportedOperationException.class, view::clone);
        assertThrows(UnsupportedOperationException.class, view::long2ObjectEntrySet);
        assertThrows(UnsupportedOperationException.class, view::keySet);
        assertThrows(UnsupportedOperationException.class, view::values);

        // SkyLightStorage.Data 的默认值与引擎映射中的默认值一致，
        // 否则共享视图的所有读者查询缺失列时都会得到不同结果。
        columns.defaultReturnValue(MIN_SECTION);
        assertEquals(MIN_SECTION, columns.get(SectionPos.asLong(5, 0, 5)));
        assertThrows(UnsupportedOperationException.class, () -> columns.defaultReturnValue(MIN_SECTION + 1));
        assertThrows(UnsupportedOperationException.class, () -> columns.put(1L, 2));
        assertThrows(UnsupportedOperationException.class, () -> columns.remove(1L));
        assertThrows(UnsupportedOperationException.class, columns::clear);
        assertThrows(UnsupportedOperationException.class, columns::clone);
        assertThrows(UnsupportedOperationException.class, columns::long2IntEntrySet);
        assertThrows(UnsupportedOperationException.class, columns::keySet);
    }

    /** SkyLightStorage 规则要求每列映射到其最高已存在区段的上方一层。无区段时不记录该列。 */
    private static void updateColumn(Long2ObjectOpenHashMap<DataLayer> live, Long2IntOpenHashMap columns, int x, int z) {
        for (int y = HEIGHT - 1; y >= 0; y--) {
            if (live.containsKey(SectionPos.asLong(x, y, z))) {
                columns.put(SectionPos.asLong(x, 0, z), y + 1);
                return;
            }
        }
        columns.remove(SectionPos.asLong(x, 0, z));
    }
}
