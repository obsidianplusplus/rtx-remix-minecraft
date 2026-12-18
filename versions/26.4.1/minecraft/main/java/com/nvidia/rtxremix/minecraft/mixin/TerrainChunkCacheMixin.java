/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.TerrainCapture26;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 替换环形缓存槽和主动卸载共用移除路径，清空一个区段也可能不再触发编译。 */
@Mixin(targets = "net.minecraft.client.multiplayer.ClientChunkCache$Storage")
abstract class TerrainChunkCacheMixin {
    @Inject(method = "onChunkRemoved", at = @At("HEAD"))
    private void rtxremix$removed(LevelChunk chunk, CallbackInfo ci) {
        TerrainCapture26.chunkRemoved(chunk);
    }

    @Inject(method = "markSectionEmpty", at = @At("HEAD"))
    private void rtxremix$empty(long section, CallbackInfo ci) {
        TerrainCapture26.sectionEmptied(section);
    }
}
