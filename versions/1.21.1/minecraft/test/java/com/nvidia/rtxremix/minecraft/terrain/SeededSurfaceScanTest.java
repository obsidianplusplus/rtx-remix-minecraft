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

/**
 * 在模拟区块列上运行从指定高度起步的扫描，并与从世界顶部逐对遍历的直接实现比较。
 * 从起始方块对往下，两者访问的方块对、顺序和状态都必须一致，最终报告相同的地表高度。
 */
class SeededSurfaceScanTest {

    // 模拟方块状态。一条规则的判断取决于上方方块，
    // 因此跨越方块对或空区段时，若上方状态传递有误，测试就能发现。
    private static final int AIR = 0;
    private static final int SOLID = 1;
    private static final int TOP_SLAB = 2;
    private static final int BOTTOM_SLAB = 3;

    private record Pair(int upperY, int upperState, int lowerY, int lowerState) {
    }

    /** 模拟区块的存储布局为 {@code blocks[x][z][y - bottomY]}。 */
    private static final class Column {
        final LevelHeightAccessor world;
        final int[][][] blocks;

        Column(int bottomY, int height) {
            world = LevelHeightAccessor.create(bottomY, height);
            blocks = new int[16][16][height];
        }

        int state(int x, int y, int z) {
            int i = y - world.getMinBuildHeight();
            return i < 0 || i >= world.getHeight() ? AIR : blocks[x][z][i];
        }

        void set(int x, int y, int z, int state) {
            blocks[x][z][y - world.getMinBuildHeight()] = state;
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

        /** {@code WORLD_SURFACE} 为最高非空气方块上方一格。整列为空时返回底部高度。 */
        int worldSurface(int x, int z) {
            for (int y = world.getMaxBuildHeight() - 1; y >= world.getMinBuildHeight(); y--) {
                if (state(x, y, z) != AIR) {
                    return y + 1;
                }
            }
            return world.getMinBuildHeight();
        }

        /** 按遍历逻辑提供区段。索引超出数组范围时与 {@code Chunk.getSection} 一样抛出异常。 */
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

    /** 直接实现从世界顶部开始的原版扫描，访问下方方块位于非空区段中的每个方块对。 */
    private static int oracle(Column c, int x, int z, List<Pair> visited) {
        LevelHeightAccessor w = c.world;
        for (int lowerY = w.getMaxBuildHeight() - 1; lowerY >= w.getMinBuildHeight(); lowerY--) {
            if (c.sectionEmpty(w.getSectionIndex(lowerY))) {
                continue;
            }
            int upperY = lowerY + 1;
            boolean upperInEmptySection = upperY >= w.getMaxBuildHeight() || c.sectionEmpty(w.getSectionIndex(upperY));
            int upperState = upperInEmptySection ? AIR : c.state(x, upperY, z);
            int lowerState = c.state(x, lowerY, z);
            visited.add(new Pair(upperY, upperState, lowerY, lowerState));
            if (blocks(upperState, lowerState)) {
                return upperY;
            }
        }
        return w.getMinBuildHeight() - 1;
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

    /** 逐列断言从指定高度开始的扫描与参考实现从起始方块对往下的遍历完全相同，并报告同一地表高度。 */
    private static void assertMatchesOracle(Column c) {
        assertMatchesOracle(c, c::worldSurface);
    }

    private static void assertMatchesOracle(Column c, SeededSurfaceScan.SurfaceHeight surface) {
        List<Pair>[][] visited = pairLists();
        int[][] surfaces = seeded(c, surface, visited);
        int minY = c.world.getMinBuildHeight() - 1;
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
        // 列 (3, 4) 的地表高度是 73，因此从 (73, 72) 这一对开始。
        // 遇到第一对阻光方块时停止，即台阶下方高度 71 的实心方块。
        assertEquals(List.of(new Pair(73, AIR, 72, TOP_SLAB), new Pair(72, TOP_SLAB, 71, SOLID)), visited[3][4]);
    }

    @Test
    void seedAtASectionBoundaryStartsInTheSectionBelow() {
        // 地面在 63 时地表高度为 64，恰好是区段底部。首个下方方块在 63，是下一区段顶层（k == 15）。
        assertMatchesOracle(flat(-64, 384, 63, SOLID));
        // 地面在 48 时地表高度为 49。首个下方方块在 48，即所在区段的 k == 0。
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
        // 高处悬浮的台阶与地面之间隔着多个空区段。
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
        // 区块其他位置有方块时，全空气列读到的是调色板的最小值。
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
        // 高度图数值超过世界顶部时，既不能抛出异常，也不能改变结果。
        // 起始值最高取原版起点，即最高非空区段上方那个区段的底部。此时遍历必须与原版完全一致。
        Column c = flat(-64, 384, 70, SOLID);
        assertMatchesOracle(c, (x, z) -> c.world.getMaxBuildHeight() + 200);
        assertMatchesOracle(c, (x, z) -> c.world.getMaxBuildHeight());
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
            // 清空若干完整区段，以覆盖起始点下方跳过空区段的行为。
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
