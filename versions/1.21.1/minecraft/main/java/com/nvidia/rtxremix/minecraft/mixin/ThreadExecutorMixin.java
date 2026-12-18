/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 为线程执行器的每个任务记录独立的耗时区间。 */
@Mixin(BlockableEventLoop.class)
public abstract class ThreadExecutorMixin {
    @Shadow
    public abstract String name();

    @Shadow
    public abstract int getPendingTasksCount();

    @Inject(method = "doRunTask", at = @At("HEAD"))
    private void rtxremix$beforeExecuteTask(Runnable task, CallbackInfo ci) {
        // 所有执行器都会经过这里，含集成服务端线程。仅在启用采样时准备性能标签。
        if (!ProfileScope.isClientTaskDrainActive()) {
            return;
        }
        ProfileScope.beginThreadExecutorTask(name(), getPendingTasksCount(), task);
    }

    @Inject(method = "doRunTask", at = @At("RETURN"))
    private void rtxremix$afterExecuteTask(Runnable task, CallbackInfo ci) {
        ProfileScope.endThreadExecutorTask();
    }
}
