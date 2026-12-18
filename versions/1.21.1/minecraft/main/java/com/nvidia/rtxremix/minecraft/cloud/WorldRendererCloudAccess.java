/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.cloud;

/** 向 Remix 云渲染器提供原版云层的动画时钟。 */
public interface WorldRendererCloudAccess {
    int rtxremix$getCloudTicks();
}
