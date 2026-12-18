/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

/** 在编译时指定当前加载器真正执行区段编译和方块实体提取的重载，跳过转发方法。 */
public final class LoaderTargets {
    public static final String COMPILE_SECTION = "compile(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";
    public static final String EXTRACT_BLOCK_ENTITY = "tryExtractRenderState("
            + "Lnet/minecraft/world/level/block/entity/BlockEntity;F"
            + "Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z"
            + "Lnet/minecraft/client/renderer/culling/Frustum;)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;";

    public static final String NEW_REGION = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;III"
            + "[Lnet/minecraft/client/renderer/chunk/SectionCopy;Lit/unimi/dsi/fastutil/longs/Long2ObjectFunction;)V";

    private LoaderTargets() {}
}
