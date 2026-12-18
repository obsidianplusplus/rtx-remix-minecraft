/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.entity.ItemStackCapture;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通过实际转换后的原版物品状态验证逐层捕获，无需打开游戏窗口。 */
@Tag("fabric")
class FabricRenderStateTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void multilevelItemEffectsAreClaimedOnceAndResetOnReuse() {
        var state = new ItemStackRenderState();
        var capture = (ItemStackCapture) state;
        var torch = new ItemStack(Items.TORCH);
        var received = new ArrayList<ItemStack>();
        var layer = new SpecialModelRenderer<Void>() {
            @Override
            public Void extractArgument(ItemStack item) {
                return null;
            }

            @Override
            public void render(Void ignored, ItemDisplayContext mode, PoseStack pose,
                    MultiBufferSource buffers, int light, int overlay, boolean foil) {
                assertSame(capture, ItemStackCapture.CURRENT.get());
                received.add(capture.rtxremix$claimEffects());
            }
        };
        state.newLayer().setupSpecialModel(layer, null, null);
        state.newLayer().setupSpecialModel(layer, null, null);
        capture.rtxremix$rememberItem(torch, true);

        var context = EntityRenderContext.get();
        context.begin(true);
        try {
            context.setBlockItemLayer(23);
            context.setHeldItemDoused(true);
            state.render(new PoseStack(), null, 0, 0);
            assertEquals(List.of(torch, ItemStack.EMPTY), received);
            assertEquals(23, context.getBlockItemLayer());
            assertTrue(context.isHeldItemDoused());
            assertNull(ItemStackCapture.CURRENT.get());

            state.clear();
            state.newLayer().setupSpecialModel(layer, null, null);
            state.render(new PoseStack(), null, 0, 0);
            assertSame(ItemStack.EMPTY, received.getLast());
        } finally {
            context.end();
        }
    }
}
