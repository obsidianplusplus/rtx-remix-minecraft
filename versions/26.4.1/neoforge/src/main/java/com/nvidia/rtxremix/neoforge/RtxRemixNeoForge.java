/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.neoforge;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;

/** FML 13 暴露模组文件路径。只在同步解包期间打开归档，不保留指向游戏模组的文件句柄。 */
@Mod(value = "rtx_remix_renderer", dist = Dist.CLIENT)
public final class RtxRemixNeoForge {
    public RtxRemixNeoForge(ModContainer container) {
        var metadata = container.getModInfo();
        Path archive = metadata.getOwningFile().getFile().getFilePath();
        String version = metadata.getVersion().toString();
        if (Files.isDirectory(archive)) {
            install(archive.resolve("native"), version);
            return;
        }
        try (var fileSystem = FileSystems.newFileSystem(archive)) {
            install(fileSystem.getPath("/native"), version);
        } catch (IOException failure) {
            LoggerFactory.getLogger(RtxRemixNeoForge.class).error("无法读取模组文件 {}", archive, failure);
        }
    }

    private static void install(Path root, String version) {
        MinecraftRuntime.install(FMLPaths.GAMEDIR.get(), Files.isDirectory(root) ? root : null,
                version, "neoforge");
    }
}
