/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取目录源的私有路径与前缀，用于区分真实精灵和配套材质文件。 */
@Mixin(DirectoryLister.class)
public interface DirectoryListerAccessor {
    @Accessor("sourcePath")
    String rtxremix$getSourcePath();

    @Accessor("idPrefix")
    String rtxremix$getIdPrefix();
}
