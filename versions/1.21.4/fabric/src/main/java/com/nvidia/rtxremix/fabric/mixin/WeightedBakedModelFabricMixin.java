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
import net.minecraft.util.random.SimpleWeightedRandomList;
import net.minecraft.util.random.WeightedRandom;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 沿用原版的随机取样与累计权重选择规则，避免为每个方块面分配迭代器和 Optional。
 * 注入回调对象能否被省略取决于虚拟机的逃逸分析。
 */
@Mixin(WeightedBakedModel.class)
public abstract class WeightedBakedModelFabricMixin {

    @Shadow
    @Final
    private SimpleWeightedRandomList<BakedModel> list;

    @Unique private int rtxremix$totalWeight;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void rtxremix$cacheWeight(CallbackInfo ci) {
        rtxremix$totalWeight = WeightedRandom.getTotalWeight(list.unwrap());
    }

    @Inject(method = "getQuads", at = @At("HEAD"), cancellable = true)
    private void rtxremix$getQuads(
            BlockState state,
            Direction face,
            RandomSource random,
            CallbackInfoReturnable<List<BakedQuad>> cir) {
        BakedModel selected = WeightedModelSelector.select(rtxremix$totalWeight, list.unwrap(), random);
        cir.setReturnValue(selected == null
                ? Collections.emptyList()
                : selected.getQuads(state, face, random));
    }
}
