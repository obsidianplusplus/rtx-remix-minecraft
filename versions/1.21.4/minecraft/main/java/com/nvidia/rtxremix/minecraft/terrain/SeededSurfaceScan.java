/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;

/** 根据世界表面高度图从接近最高方块的位置开始原版天光扫描，跳过已知的空气。 */
public final class SeededSurfaceScan {

    /** 当前列的世界表面高度。 */
    public interface SurfaceHeight {
        int get(int localX, int localZ);
    }

    /** 从世界底部开始编号的区段。 */
    public interface Sections<S> {
        boolean isEmpty(int index);

        /** 查询非空区段中的局部方块状态。 */
        S state(int index, int localX, int localY, int localZ);
    }

    /** 判断上下相邻的方块面是否阻挡天光。 */
    public interface FaceBlocksLight<S> {
        boolean test(BlockPos upperPos, S upperState, BlockPos lowerPos, S lowerState);
    }

    /** 接收已限制在调色板最低值以上的表面高度。 */
    public interface SurfaceSink {
        void set(int localX, int localZ, int surfaceY);
    }

    private SeededSurfaceScan() {
    }

    /** 在世界高度范围内计算每一列的天光表面。 */
    public static <S> void refreshSurfaceY(LevelHeightAccessor world, int highestNonEmptySection, SurfaceHeight surface,
                                           S air, Sections<S> sections, FaceBlocksLight<S> faceBlocksLight,
                                           SurfaceSink sink) {
        int minY = world.getMinY() - 1;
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

    /** 从给定上界的相邻两个方块开始向下扫描，沿用原版的面遮挡判断。 */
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
