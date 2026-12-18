/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.chunk.LevelChunk;

/** 对齐游戏版本间的帧计时、颜色和区块查询接口。 */
public final class MinecraftRenderAccess {
    // 编译期常量由 Mixin 注解处理器按本版映射重写。
    public static final String ADVANCE_TIME = "Lnet/minecraft/client/Timer;advanceTime(J)I";
    public static final String RENDER_FRAME =
            "Lnet/minecraft/client/renderer/GameRenderer;render(FJZ)V";

    private MinecraftRenderAccess() {}

    public static boolean isGameLoadFinished(Minecraft client) {
        // 此版 GameRenderer.render 仅检查世界是否存在以及本帧是否推进。
        return client.level != null;
    }

    public static float partialTick(Minecraft client, boolean ignoreFreeze) {
        // 旧版计时器只公开已经处理暂停状态的插值系数。
        return client.getFrameTime();
    }

    public static int dyeArgb(DyeColor dye) {
        float[] rgb = dye.getTextureDiffuseColors();
        return 0xff000000 | Math.round(rgb[0] * 255) << 16
                | Math.round(rgb[1] * 255) << 8 | Math.round(rgb[2] * 255);
    }

    public static boolean hasColor(RenderType layer) {
        return layer.format().getElements().contains(DefaultVertexFormat.ELEMENT_COLOR);
    }

    public static boolean sortOnUpload(RenderType layer) {
        return layer == RenderType.translucent() || layer == RenderType.translucentMovingBlock();
    }

    public static boolean sectionEmpty(LevelChunk chunk, int sectionY) {
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        return index < 0 || index >= chunk.getSectionsCount() || chunk.getSection(index).hasOnlyAir();
    }
}
