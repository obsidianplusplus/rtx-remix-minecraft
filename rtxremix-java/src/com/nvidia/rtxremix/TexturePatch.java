/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;

/**
 * 描述对已有纹理第 0 级渐远纹理的单个矩形补丁更新。
 */
public class TexturePatch {
    public int dstX;
    public int dstY;
    public int width;
    public int height;
    public ByteBuffer pixelData;
    public int rowPitch;
    public int format = TextureFormat.RGBA8_UNORM;
}
