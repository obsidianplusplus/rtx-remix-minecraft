/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 加载器适配层捕获的单个渲染层的零拷贝视图。 */
public interface CapturedEntityLayer {
    EntityTextureKey textureId();
    EntitySurfaceMode surfaceMode();
    CapturedEntityGeometry geometry();
    int layerIndex();
    EntityTopology topology();
    boolean transientGeometry();
    boolean isVanillaPlayerSkinLayer(Object owner);
}
