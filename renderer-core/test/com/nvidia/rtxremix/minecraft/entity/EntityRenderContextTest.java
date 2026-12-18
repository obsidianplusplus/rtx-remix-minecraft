/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityRenderContextTest {

    private final EntityRenderContext context = EntityRenderContext.get();

    @BeforeEach
    @AfterEach
    void closeAnyOpenCapture() {
        context.reset();
    }

    @Test
    void nestedBeginKeepsTheOuterPassFlagAndBoneCounter() {
        // 刷怪笼的展示实体从方块实体捕获过程内部经分派器绘制，其骨骼必须计入外层捕获。
        context.begin(true);
        context.pushBone(new Matrix4f());
        context.pushBone(new Matrix4f());

        context.begin(false);
        context.pushBone(new Matrix4f());
        context.end();

        assertTrue(context.isActive());
        assertTrue(context.isRemixPass(), "the inner boundary must not overwrite the pass flag");
        assertEquals(3, context.getBoneCount(), "inner bones append to the outer capture");

        context.end();
        assertFalse(context.isActive());
        assertFalse(context.isRemixPass());
    }

    @Test
    void depthZeroBeginResetsBonesAndItemState() {
        // 在所有捕获范围之外写入的状态不能泄漏到下一次捕获。
        context.setActiveHand("main-hand");
        context.setBlockItemLayer(2);
        context.pushBone(new Matrix4f());

        context.begin(true);

        assertEquals(0, context.getBoneCount());
        assertEquals(EntityRenderContext.NO_BLOCK_ITEM, context.getBlockItemLayer());
        context.pushBone(new Matrix4f());
        assertNull(context.handForTransform(0), "the active hand was cleared before the first bone");
    }

    @Test
    void resetClosesAnyDepthAndKeepsTheBoneCountReadable() {
        context.begin(true);
        context.begin(true);
        context.pushBone(new Matrix4f());

        context.reset();

        assertFalse(context.isActive());
        assertFalse(context.isRemixPass());
        assertEquals(1, context.getBoneCount(), "the owner snapshots bones after the capture closes");

        context.begin(true);
        assertEquals(0, context.getBoneCount(), "the next outermost begin restarts numbering");
    }

    @Test
    void endAtDepthZeroIsHarmless() {
        context.end();
        assertFalse(context.isActive());

        // 嵌套深度没有降到负数，一次 begin 仍能开启范围，一次 end 仍能关闭。
        context.begin(true);
        assertTrue(context.isActive());
        context.end();
        assertFalse(context.isActive());
    }
}
