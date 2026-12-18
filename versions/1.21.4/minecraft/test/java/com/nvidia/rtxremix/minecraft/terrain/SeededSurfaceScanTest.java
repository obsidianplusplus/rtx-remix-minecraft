/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 使用合成区块列，将从高度图开始的扫描与朴素全列扫描逐列比较。 */
class SeededSurfaceScanTest {

    // 模拟方块状态，特意让其中一条遮挡规则依赖上方方块。
    private static final int AIR = 0;
    private static final int SOLID = 1;
    private static final int TOP_SLAB = 2;
    private static final int BOTTOM_SLAB = 3;

    private record Pair(int upperY, int upperState, int lowerY, int lowerState) {
    }

    /** 合成区块的纵坐标以世界底部为零点。 */
    private static final class Column {
        final LevelHeightAccessor world;
        final int[][][] blocks;

        Column(int bottomY, int height) {
            world = LevelHeightAccessor.create(bottomY, height);
            blocks = new int[16][16][height];
        }

        int state(int x, int y, int z) {
            int i = y - world.getMinY();
            return i < 0 || i >= world.getHeight() ? AIR : blocks[x][z][i];
        }

        void set(int x, int y, int z, int state) {
            blocks[x][z][y - world.getMinY()] = state;
        }

        boolean sectionEmpty(int index) {
            int bottom = SectionPos.sectionToBlockCoord(world.getSectionYFromSectionIndex(index));
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = bottom; y < bottom + 16; y++) {
                        if (state(x, y, z) != AIR) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        int highestNonEmptySection() {
            for (int i = world.getSectionsCount() - 1; i >= 0; i--) {
                if (!sectionEmpty(i)) {
                    return i;
                }
            }
            return -1;
        }

        /** 世界表面是最高非空气方块的上一格，空列取世界底部。 */
        int worldSurface(int x, int z) {
            for (int y = world.getMaxY(); y >= world.getMinY(); y--) {
                if (state(x, y, z) != AIR) {
                    return y + 1;
                }
            }
            return world.getMinY();
        }

        /** 按实际扫描规则提供区段；索引越界时抛出异常。 */
        SeededSurfaceScan.Sections<Integer> sections() {
            return new SeededSurfaceScan.Sections<>() {
                @Override
                public boolean isEmpty(int index) {
                    return sectionEmpty(Objects.checkIndex(index, world.getSectionsCount()));
                }

                @Override
                public Integer state(int index, int localX, int localY, int localZ) {
                    Objects.checkIndex(index, world.getSectionsCount());
                    return Column.this.state(localX, SectionPos.sectionToBlockCoord(world.getSectionYFromSectionIndex(index)) + localY, localZ);
                }
            };
        }
    }

    private static boolean blocks(int upperState, int lowerState) {
        return lowerState == SOLID || (upperState == BOTTOM_SLAB && lowerState == TOP_SLAB);
    }

    /** 从世界顶部开始完整检查所有相邻方块对，作为对照结果。 */
    private static int oracle(Column c, int x, int z, List<Pair> visited) {
        LevelHeightAccessor w = c.world;
        for (int lowerY = w.getMaxY(); lowerY >= w.getMinY(); lowerY--) {
            if (c.sectionEmpty(w.getSectionIndex(lowerY))) {
                continue;
            }
            int upperY = lowerY + 1;
            boolean upperInEmptySection = upperY >= w.getMaxY() + 1 || c.sectionEmpty(w.getSectionIndex(upperY));
            int upperState = upperInEmptySection ? AIR : c.state(x, upperY, z);
            int lowerState = c.state(x, lowerY, z);
            visited.add(new Pair(upperY, upperState, lowerY, lowerState));
            if (blocks(upperState, lowerState)) {
                return upperY;
            }
        }
        return w.getMinY() - 1;
    }

    private static int[][] seeded(Column c, SeededSurfaceScan.SurfaceHeight surface, List<Pair>[][] visited) {
        int[][] result = new int[16][16];
        int[] column = new int[2];
        SeededSurfaceScan.FaceBlocksLight<Integer> predicate = (upperPos, upperState, lowerPos, lowerState) -> {
            visited[column[0]][column[1]].add(new Pair(upperPos.getY(), upperState, lowerPos.getY(), lowerState));
            assertEquals(column[0], upperPos.getX());
            assertEquals(column[1], lowerPos.getZ());
            assertEquals(upperPos.getY() - 1, lowerPos.getY());
            return blocks(upperState, lowerState);
        };
        SeededSurfaceScan.SurfaceHeight tracking = (x, z) -> {
            column[0] = x;
            column[1] = z;
            return surface.get(x, z);
        };
        SeededSurfaceScan.refreshSurfaceY(c.world, c.highestNonEmptySection(), tracking, AIR, c.sections(), predicate,
                (x, z, y) -> result[x][z] = y);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Pair>[][] pairLists() {
        List<Pair>[][] lists = new List[16][16];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                lists[x][z] = new ArrayList<>();
            }
        }
        return lists;
    }

    /** 逐列核对从指定种子开始的扫描与完整扫描结果。 */
    private static void assertMatchesOracle(Column c) {
        assertMatchesOracle(c, c::worldSurface);
    }

    private static void assertMatchesOracle(Column c, SeededSurfaceScan.SurfaceHeight surface) {
        List<Pair>[][] visited = pairLists();
        int[][] surfaces = seeded(c, surface, visited);
        int minY = c.world.getMinY() - 1;
        int vanillaStart = c.highestNonEmptySection() == -1
                ? minY
                : SectionPos.sectionToBlockCoord(c.world.getSectionYFromSectionIndex(c.highestNonEmptySection()) + 1);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                List<Pair> expectedAll = new ArrayList<>();
                int expected = Math.max(oracle(c, x, z, expectedAll), minY);
                int seed = Math.min(surface.get(x, z), vanillaStart);
                List<Pair> expectedFromSeed = expectedAll.stream().filter(p -> p.upperY() <= seed).toList();
                String where = "column " + x + "," + z + " seed " + seed;
                assertEquals(expected, surfaces[x][z], where);
                assertEquals(expectedFromSeed, visited[x][z], where);
            }
        }
    }

    private static Column flat(int bottomY, int height, int groundY, int state) {
        Column c = new Column(bottomY, height);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = bottomY; y <= groundY; y++) {
                    c.set(x, y, z, state);
                }
            }
        }
        return c;
    }

    @Test
    void seedInTheMiddleOfASectionVisitsTheOraclePairsFromTheSeed() {
        Column c = flat(-64, 384, 70, SOLID);
        c.set(3, 71, 4, SOLID);
        c.set(3, 72, 4, TOP_SLAB);
        assertMatchesOracle(c);
        List<Pair>[][] visited = pairLists();
        seeded(c, c::worldSurface, visited);
        // 列 (3,4) 的表面高度为 73，从方块对 (73,72) 开始。
        assertEquals(List.of(new Pair(73, AIR, 72, TOP_SLAB), new Pair(72, TOP_SLAB, 71, SOLID)), visited[3][4]);
    }

    @Test
    void seedAtASectionBoundaryStartsInTheSectionBelow() {
        // 地面为 63 时表面 64 恰好位于区段底部，第一个下方方块位于前一区段。
        assertMatchesOracle(flat(-64, 384, 63, SOLID));
        // 地面为 48 时第一个下方方块正好是该区段的第零层。
        assertMatchesOracle(flat(-64, 384, 48, SOLID));
    }

    @Test
    void emptySectionsBelowTheSeedAreSkippedWithTheAirReset() {
        Column c = new Column(-64, 384);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                c.set(x, -60, z, SOLID);
            }
        }
        // 高空台阶与地面之间存在多个全空区段。
        c.set(5, 100, 5, TOP_SLAB);
        c.set(9, 100, 9, BOTTOM_SLAB);
        c.set(9, 99, 9, TOP_SLAB);
        assertMatchesOracle(c);
    }

    @Test
    void aSingleBlockAtTheBottomAndAnAllAirColumn() {
        Column c = new Column(-64, 384);
        c.set(0, -64, 0, SOLID);
        assertMatchesOracle(c);
        List<Pair>[][] visited = pairLists();
        int[][] surfaces = seeded(c, c::worldSurface, visited);
        assertEquals(-63, surfaces[0][0]);
        // 区块其他列有方块时，纯空气列仍应返回调色板最小值。
        assertEquals(-65, surfaces[1][1]);
    }

    @Test
    void aColumnWithoutABlockingPairReportsTheMinimum() {
        Column c = new Column(-64, 384);
        c.set(2, 10, 2, TOP_SLAB);
        c.set(2, 9, 2, TOP_SLAB);
        assertMatchesOracle(c);
        List<Pair>[][] visited = pairLists();
        assertEquals(-65, seeded(c, c::worldSurface, visited)[2][2]);
    }

    @Test
    void seedAtTheWorldTopReadsAirAbove() {
        Column c = flat(0, 256, 254, SOLID);
        c.set(7, 255, 7, SOLID);
        assertMatchesOracle(c);
    }

    @Test
    void aWhollyEmptyChunkFillsTheMinimum() {
        Column c = new Column(-64, 384);
        int[][] surfaces = seeded(c, c::worldSurface, pairLists());
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                assertEquals(-65, surfaces[x][z]);
            }
        }
    }

    @Test
    void aHeightAboveVanillaStartIsClampedToIt() {
        // 高于世界上界的高度图值不应抛出异常或改变扫描结果。
        Column c = flat(-64, 384, 70, SOLID);
        assertMatchesOracle(c, (x, z) -> c.world.getMaxY() + 1 + 200);
        assertMatchesOracle(c, (x, z) -> c.world.getMaxY() + 1);
    }

    @Test
    void randomColumnsMatchTheOracle() {
        Random random = new Random(20260918L);
        for (int trial = 0; trial < 40; trial++) {
            int bottomY = random.nextBoolean() ? -64 : 0;
            Column c = new Column(bottomY, random.nextBoolean() ? 384 : 256);
            int sections = c.world.getSectionsCount();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    int ground = bottomY + random.nextInt(c.world.getHeight() / 2);
                    for (int y = bottomY; y <= ground; y++) {
                        c.set(x, y, z, random.nextInt(10) == 0 ? AIR : SOLID);
                    }
                    for (int i = random.nextInt(4); i > 0; i--) {
                        int y = bottomY + random.nextInt(c.world.getHeight());
                        c.set(x, y, z, 1 + random.nextInt(3));
                    }
                }
            }
            // 清空若干完整区段，验证种子下方的空区段跳过逻辑。
            for (int i = random.nextInt(3); i > 0; i--) {
                int index = random.nextInt(sections);
                int bottom = SectionPos.sectionToBlockCoord(c.world.getSectionYFromSectionIndex(index));
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = bottom; y < bottom + 16; y++) {
                            c.set(x, y, z, AIR);
                        }
                    }
                }
            }
            assertMatchesOracle(c);
        }
    }
}
