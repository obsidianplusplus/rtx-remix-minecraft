/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ShaderInstance.class)
abstract class ShaderInstanceFabricMixin {
    // 原版对着色器文件统一使用 minecraft 命名空间。只为本模组的着色器还原资源路径。
    @WrapOperation(method = {"<init>", "getOrCreate"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)"
                    + "Lnet/minecraft/resources/ResourceLocation;"))
    private static ResourceLocation rtxremix$shaderPath(String path, Operation<ResourceLocation> original) {
        String prefix = "shaders/core/" + MinecraftPlatform.RESOURCE_NAMESPACE + ":";
        if (path.startsWith(prefix)) {
            return ResourceLocation.fromNamespaceAndPath(
                    MinecraftPlatform.RESOURCE_NAMESPACE, "shaders/core/" + path.substring(prefix.length()));
        }
        return original.call(path);
    }
}
