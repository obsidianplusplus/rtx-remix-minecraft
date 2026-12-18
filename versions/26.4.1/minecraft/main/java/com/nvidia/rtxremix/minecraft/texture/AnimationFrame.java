/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

/** 动画真正选中的图像序号，不能用播放列表位置代替。 */
public interface AnimationFrame {
    int rtxremix$frame();
}
