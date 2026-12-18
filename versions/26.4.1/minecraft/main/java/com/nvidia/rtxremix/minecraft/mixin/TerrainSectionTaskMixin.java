/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.minecraft.terrain.TerrainSectionCapture;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(SectionTask.class)
abstract class TerrainSectionTaskMixin {
    @Shadow protected volatile boolean isCancelled;

    /** 区段任务在上传期间仍可能取消；只接收最终成功的编译结果，异常退出时同样清理线程状态。 */
    @WrapMethod(method = "runTask")
    private SectionTaskResult rtxremix$run(SectionBufferBuilderPack buffers, Operation<SectionTaskResult> original) {
        SectionTaskResult result = null;
        try {
            result = original.call(buffers);
            return result;
        } finally {
            TerrainSectionCapture.finish(result == SectionTaskResult.SUCCESSFUL && !isCancelled);
        }
    }
}
