/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.nvidia.rtxremix.minecraft.LoaderTargets;
import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import com.nvidia.rtxremix.minecraft.entity.EntityOwner26;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 方块实体沿用同一套延迟提交和刚性支点捕获，无可见模型时原版允许返回空状态。 */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class EntityBlockDispatcherMixin {
    // NeoForge 的重载在末尾追加视锥参数，两个入口只读取共同的方块实体参数与返回值。
    @Inject(method = LoaderTargets.EXTRACT_BLOCK_ENTITY, at = @At("RETURN"))
    private void rtxremix$owner(CallbackInfoReturnable<BlockEntityRenderState> result,
                               @Local(argsOnly = true) BlockEntity entity) {
        if (result.getReturnValue() instanceof EntityOwner26 state) state.rtxremix$setOwner(entity);
    }

    @Inject(method = "submit", at = @At("HEAD"))
    private void rtxremix$begin(BlockEntityRenderState state, PoseStack poses, SubmitNodeCollector collector,
                               CameraRenderState camera, CallbackInfo ci) {
        EntityCapture26.enterOwner(state);
    }

    @Inject(method = "submit", at = @At("RETURN"))
    private void rtxremix$end(CallbackInfo ci) {
        EntityCapture26.leaveOwner();
    }
}
