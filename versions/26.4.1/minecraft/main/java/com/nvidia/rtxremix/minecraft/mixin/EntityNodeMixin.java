/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 原版先按实体提交，再按材质批量绘制。将节点与提交时的所有者绑定，避免依赖批次顺序。 */
@Mixin({ModelFeatureRenderer.Submit.class, ItemFeatureRenderer.Submit.class})
abstract class EntityNodeMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void rtxremix$node(CallbackInfo ci) {
        EntityCapture26.remember(this);
    }
}
