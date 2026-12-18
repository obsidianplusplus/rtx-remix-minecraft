/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.renderpearl.api.device.GpuBackend;

@Mixin(Minecraft.class)
abstract class ClientLifecycleMixin {
    // 只改变默认自动选择，不写入 options.txt。明确指定的 Vulkan 仍由原版接管。
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/PreferredGraphicsApi;getBackendsToTry()[Lcom/mojang/renderpearl/api/device/GpuBackend;"))
    private GpuBackend[] rtxremix$selectBackend(PreferredGraphicsApi requested) {
        return MinecraftRuntime.preferredBackend(requested).getBackendsToTry();
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"))
    private void rtxremix$begin(boolean advanceGameTime, CallbackInfo ci) {
        MinecraftRuntime.begin((Minecraft) (Object) this);
    }

    @Inject(method = "close", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;close()V", shift = At.Shift.AFTER))
    private void rtxremix$afterWindowClose(CallbackInfo ci) {
        MinecraftRuntime.afterWindowClose();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void rtxremix$shutdown(CallbackInfo ci) {
        MinecraftRuntime.close();
    }
}
