/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.MultipartModelSelector;
import org.apache.commons.lang3.tuple.Pair;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.MultiPartBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;

/**
 * 沿用原版的部件筛选和随机种子，复用各部件的随机数生成器。
 * 调用方只读模型四边形列表，因此只有命中多个部件时才需要分配拼接结果。
 */
@Mixin(MultiPartBakedModel.class)
public abstract class MultipartBakedModelFabricMixin {

    @Shadow
    @Final
    private List<Pair<Predicate<BlockState>, BakedModel>> selectors;

    @Shadow
    @Final
    private Map<BlockState, BitSet> selectorCache;

    @Inject(method = "getQuads", at = @At("HEAD"), cancellable = true)
    private void rtxremix$getQuads(
            BlockState state,
            Direction face,
            RandomSource random,
            CallbackInfoReturnable<List<BakedQuad>> cir) {
        if (state == null) {
            cir.setReturnValue(List.of());
            return;
        }
        BitSet selected = MultipartModelSelector.selected(selectors, selectorCache, state);
        long seed = random.nextLong();
        List<BakedQuad> result = null;
        for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) {
            LegacyRandomSource partRandom = MultipartModelSelector.partRandom(seed);
            List<BakedQuad> quads =
                    selectors.get(i).getRight().getQuads(state, face, partRandom);
            result = MultipartModelSelector.append(result, quads);
        }
        cir.setReturnValue(MultipartModelSelector.finish(result));
    }
}
