/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.nvidia.rtxremix.minecraft.LoaderTargets;
import com.nvidia.rtxremix.minecraft.terrain.TerrainRegion;
import com.nvidia.rtxremix.minecraft.terrain.TerrainSectionCapture;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionCompiler.class)
abstract class TerrainSectionCompilerMixin {
    @Shadow @Final private FluidStateModelSet fluidModelSet;

    // NeoForge 的四参数重载委托给五参数实现。只在真正创建流体渲染器的编译入口开始一次捕获。
    @Inject(method = LoaderTargets.COMPILE_SECTION, at = @At(value = "FIELD", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/chunk/SectionCompiler;fluidModelSet:Lnet/minecraft/client/renderer/block/FluidStateModelSet;"))
    private void rtxremix$begin(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                @Local(argsOnly = true) SectionPos pos,
                                @Local(argsOnly = true) RenderSectionRegion region) {
        TerrainSectionCapture.begin(pos, ((TerrainRegion) region).rtxremix$captureToken(), fluidModelSet);
    }

    /** 复用原版唯一一次方块遍历，同时记录空气、遮光和方块光源，不改变原版读取结果。 */
    @WrapOperation(method = LoaderTargets.COMPILE_SECTION, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState rtxremix$block(RenderSectionRegion region, BlockPos pos, Operation<BlockState> original) {
        BlockState state = original.call(region, pos);
        TerrainSectionCapture.block(pos, state);
        return state;
    }
}
