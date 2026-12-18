/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 创建纹理、更新补丁和互操作图像使用的图像格式。与 {@code remixapi_ImageFormat} 一样，各值均与相应的 {@code VkFormat} 一致。
 */
public final class TextureFormat {
    /** RGBA 每通道 8 位，线性颜色空间。 */
    public static final int RGBA8_UNORM = 37;
    
    /** RGBA 每通道 8 位，sRGB 颜色空间，已做伽马校正。 */
    public static final int RGBA8_SRGB = 43;
    
    /** BGRA 每通道 8 位，线性颜色空间。 */
    public static final int BGRA8_UNORM = 44;
    
    /** BGRA 每通道 8 位，sRGB 颜色空间，已做伽马校正。 */
    public static final int BGRA8_SRGB = 50;

    /** 单通道 8 位，适用于粗糙度、金属度和高度。 */
    public static final int R8_UNORM = 9;

    /** 双通道各 8 位，适用于法线的 XY 分量。 */
    public static final int RG8_UNORM = 16;

    /** RGBA 每通道 16 位半精度浮点数，适用于 HDR。 */
    public static final int RGBA16_SFLOAT = 97;

    /** RGBA 每通道 32 位浮点数，适用于全精度 HDR。 */
    public static final int RGBA32_SFLOAT = 109;

    /** 单通道 32 位浮点数。 */
    public static final int R32_SFLOAT = 100;

    private TextureFormat() {}
}
