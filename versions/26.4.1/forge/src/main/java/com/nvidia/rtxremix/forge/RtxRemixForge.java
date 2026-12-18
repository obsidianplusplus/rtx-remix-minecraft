/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.nio.file.Files;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;

/** 使用 Forge 管理的模组文件系统定位原生组件，解包和渲染由共享客户端处理。 */
@Mod("rtx_remix_renderer")
public final class RtxRemixForge {
    public RtxRemixForge(FMLJavaModLoadingContext context) {
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        var metadata = context.getContainer().getModInfo();
        var root = metadata.getOwningFile().getFile().findResource("native");
        MinecraftRuntime.install(FMLPaths.GAMEDIR.get(), Files.isDirectory(root) ? root : null,
                metadata.getVersion().toString(), "forge");
    }
}
