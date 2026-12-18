/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.WeightedModelSelector;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.List;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 沿用原版的随机取样与累计权重选择规则，避免为每个方块面分配迭代器和 Optional。
 * 注入回调对象能否被省略取决于虚拟机的逃逸分析。
 */
@Mixin(WeightedBakedModel.class)
public abstract class WeightedBakedModelFabricMixin {

    @Shadow
    @Final
    private int totalWeight;

    @Shadow
    @Final
    private List<WeightedEntry.Wrapper<BakedModel>> list;

    @Inject(method = "getQuads", at = @At("HEAD"), cancellable = true)
    private void rtxremix$getQuads(
            BlockState state,
            Direction face,
            RandomSource random,
            CallbackInfoReturnable<List<BakedQuad>> cir) {
        BakedModel selected = WeightedModelSelector.select(totalWeight, list, random);
        cir.setReturnValue(selected == null
                ? Collections.emptyList()
                : selected.getQuads(state, face, random));
    }
}
