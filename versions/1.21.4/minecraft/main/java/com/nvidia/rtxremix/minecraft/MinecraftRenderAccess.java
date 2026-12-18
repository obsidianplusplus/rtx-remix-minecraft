/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.chunk.LevelChunk;

/** 对齐游戏版本间的帧计时、颜色和区块查询接口。 */
public final class MinecraftRenderAccess {
    // 编译期常量由 Mixin 注解处理器按本版映射重写。
    public static final String ADVANCE_TIME = "Lnet/minecraft/client/DeltaTracker$Timer;advanceTime(JZ)I";
    public static final String RENDER_FRAME =
            "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V";

    private MinecraftRenderAccess() {}

    public static boolean isGameLoadFinished(Minecraft client) {
        return client.isGameLoadFinished();
    }

    public static float partialTick(Minecraft client, boolean ignoreFreeze) {
        return client.getDeltaTracker().getGameTimeDeltaPartialTick(ignoreFreeze);
    }

    public static int dyeArgb(DyeColor dye) {
        return dye.getTextureDiffuseColor();
    }

    public static boolean hasColor(RenderType layer) {
        return layer.format().getElements().contains(VertexFormatElement.COLOR);
    }

    public static boolean sortOnUpload(RenderType layer) {
        return layer.sortOnUpload();
    }

    public static boolean sectionEmpty(LevelChunk chunk, int sectionY) {
        return chunk.isSectionEmpty(sectionY);
    }
}
