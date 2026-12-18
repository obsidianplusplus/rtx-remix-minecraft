/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.fabric.RtxRemixCommonMod;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackCompatibility;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.world.flag.FeatureFlagSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BuiltInPackSource.class)
abstract class BuiltInPacksFabricMixin {
    @Shadow @Final private PackType packType;

    @Inject(method = "loadPacks", at = @At("TAIL"))
    private void rtxremix$builtins(Consumer<Pack> packs, CallbackInfo ci) {
        FabricLoader loader = FabricLoader.getInstance();
        // 如果其他模组已提供统一的模组资源包，避免重复合并同一组数据和纹理。
        if (loader.isModLoaded("fabric-resource-loader-v0")) {
            return;
        }
        var root = loader.getModContainer(RtxRemixCommonMod.MOD_ID).orElseThrow().getRootPaths()
                .stream().filter(path -> Files.isDirectory(path.resolve(packType.getDirectory())))
                .findFirst().orElseThrow();
        // 与安装器中原版、模组、玩家资源包的排序约定一致。
        var title = Component.literal("RTX Remix 内置资源");
        var location = new PackLocationInfo("fabric", title, PackSource.BUILT_IN, Optional.empty());
        var metadata = new Pack.Metadata(
                title, PackCompatibility.COMPATIBLE, FeatureFlagSet.of(), List.of());
        packs.accept(new Pack(location, new PathPackResources.PathResourcesSupplier(root),
                metadata, new PackSelectionConfig(true, Pack.Position.BOTTOM, false)));
    }
}
