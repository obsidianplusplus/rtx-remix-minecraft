/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.fabric.RtxRemixMod;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftFabricMixin {
    @Shadow @Final private ReloadableResourceManager resourceManager;

    // 图集的监听器已注册，但尚未发起第一次资源加载。
    @Inject(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/repository/PackRepository;openAllSelected()Ljava/util/List;"))
    private void rtxremix$registerReload(CallbackInfo ci) {
        resourceManager.registerReloadListener(
                (ResourceManagerReloadListener) RtxRemixMod.CLIENT_RUNTIME::onClientResourcesReload);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void rtxremix$afterTick(CallbackInfo ci) {
        var client = (Minecraft) (Object) this;
        var runtime = RtxRemixMod.CLIENT_RUNTIME;
        runtime.handleKeyMappings(client, RtxRemixMod.HELD_LIGHTS, RtxRemixMod.TOGGLE_RTX);
        runtime.onClientTick(client);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void rtxremix$stop(CallbackInfo ci) {
        RtxRemixMod.CLIENT_RUNTIME.onClientStopping();
    }
}
