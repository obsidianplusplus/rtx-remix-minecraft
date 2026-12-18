/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;

/** 沿用原版天光表面扫描，从 WORLD_SURFACE 高度开始逐列向下检查。 */
public final class SeededSurfaceScan {

    /** 一个方块列的 WORLD_SURFACE 高度。 */
    public interface SurfaceHeight {
        int get(int localX, int localZ);
    }

    /** 从世界底部开始编号的区段访问接口，与原版区块索引一致。 */
    public interface Sections<S> {
        boolean isEmpty(int index);

        /** 读取指定区段中局部坐标处的状态，仅针对非空区段调用。 */
        S state(int index, int localX, int localY, int localZ);
    }

    /** 按原版规则判断上下相邻方块的接触面能否阻挡天光。 */
    public interface FaceBlocksLight<S> {
        boolean test(BlockPos upperPos, S upperState, BlockPos lowerPos, S lowerState);
    }

    /** 接收当前列的表面高度，结果已限制在调色板允许的最低值以上。 */
    public interface SurfaceSink {
        void set(int localX, int localZ, int surfaceY);
    }

    private SeededSurfaceScan() {
    }

    /** 根据世界高度范围和区段数据计算所有方块列的天光表面。 */
    public static <S> void refreshSurfaceY(LevelHeightAccessor world, int highestNonEmptySection, SurfaceHeight surface,
                                           S air, Sections<S> sections, FaceBlocksLight<S> faceBlocksLight,
                                           SurfaceSink sink) {
        int minY = world.getMinBuildHeight() - 1;
        if (highestNonEmptySection == -1) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    sink.set(x, z, minY);
                }
            }
            return;
        }
        int vanillaStart = SectionPos.sectionToBlockCoord(world.getSectionYFromSectionIndex(highestNonEmptySection) + 1);
        BlockPos.MutableBlockPos upper = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos lower = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int seed = Math.min(surface.get(x, z), vanillaStart);
                int found = walkDownFrom(world, seed, x, z, upper, lower, air, sections, faceBlocksLight, minY);
                sink.set(x, z, Math.max(found, minY));
            }
        }
    }

    /** 从 upperY 与其下一格组成的方块对开始，执行原版向下寻找遮光表面的逻辑。 */
    private static <S> int walkDownFrom(LevelHeightAccessor world, int upperY, int localX, int localZ,
                                        BlockPos.MutableBlockPos upper, BlockPos.MutableBlockPos lower, S air, Sections<S> sections,
                                        FaceBlocksLight<S> faceBlocksLight, int minY) {
        upper.set(localX, upperY, localZ);
        lower.set(localX, upperY - 1, localZ);
        S upperState = stateAt(world, upperY, localX, localZ, air, sections);
        int startIndex = world.getSectionIndex(upperY - 1);
        int startK = (upperY - 1) & 15;
        for (int j = startIndex; j >= 0; --j) {
            if (sections.isEmpty(j)) {
                upperState = air;
                upper.setY(SectionPos.sectionToBlockCoord(world.getSectionYFromSectionIndex(j)));
                lower.setY(upper.getY() - 1);
                continue;
            }
            for (int k = j == startIndex ? startK : 15; k >= 0; --k) {
                S lowerState = sections.state(j, localX, k, localZ);
                if (faceBlocksLight.test(upper, upperState, lower, lowerState)) {
                    return upper.getY();
                }
                upperState = lowerState;
                upper.set(lower);
                lower.move(Direction.DOWN);
            }
        }
        return minY;
    }

    private static <S> S stateAt(LevelHeightAccessor world, int y, int localX, int localZ, S air, Sections<S> sections) {
        int index = world.getSectionIndex(y);
        if (index < 0 || index >= world.getSectionsCount() || sections.isEmpty(index)) {
            return air;
        }
        return sections.state(index, localX, y & 15, localZ);
    }
}
