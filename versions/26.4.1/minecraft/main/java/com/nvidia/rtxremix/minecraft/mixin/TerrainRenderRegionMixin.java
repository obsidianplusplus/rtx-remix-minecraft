/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.LoaderTargets;
import com.nvidia.rtxremix.minecraft.terrain.TerrainCapture26;
import com.nvidia.rtxremix.minecraft.terrain.TerrainRegion;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSectionRegion.class)
abstract class TerrainRenderRegionMixin implements TerrainRegion {
    @Shadow @Final private ClientLevel level;
    @Shadow @Final private int minSectionX;
    @Shadow @Final private int minSectionZ;
    @Unique private BlockDataQueue.CaptureToken rtxremix$token;

    // 只在完成字段初始化的实际构造器中获取一次令牌，避免转发构造器重复登记。
    @Inject(method = LoaderTargets.NEW_REGION, at = @At("RETURN"))
    private void rtxremix$snapshot(CallbackInfo ci) {
        int radius = RenderSectionRegion.RADIUS;
        rtxremix$token = TerrainCapture26.snapshot(level, minSectionX + radius, minSectionZ + radius);
    }

    @Override
    public BlockDataQueue.CaptureToken rtxremix$captureToken() {
        return rtxremix$token;
    }
}
