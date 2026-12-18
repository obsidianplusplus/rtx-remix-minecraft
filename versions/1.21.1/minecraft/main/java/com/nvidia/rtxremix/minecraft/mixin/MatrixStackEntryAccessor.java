/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 回收矩阵条目时保留法线归一化状态。 */
@Mixin(PoseStack.Pose.class)
public interface MatrixStackEntryAccessor {

    @Accessor("trustedNormals")
    boolean rtxremix$getCanSkipNormalization();

    @Accessor("trustedNormals")
    void rtxremix$setCanSkipNormalization(boolean canSkipNormalization);
}
