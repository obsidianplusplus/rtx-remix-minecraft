/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 描述纹理用途，影响渐远纹理生成和编码转换。格式（如 SRGB 与 UNORM）控制位数据的解释方式，用途决定处理方式。
 */
public final class TexturePurpose {
    /** 颜色、反照率及自发光纹理使用标准线性渐远过滤。 */
    public static final int COLOR = 0;

    /** 线性数据（粗糙度、金属度和不透明度）使用线性渐远过滤。 */
    public static final int DATA = 1;

    /** DirectX 约定的法线贴图，Y 正向朝下，内部转换为八面体编码。 */
    public static final int NORMAL_DX = 2;

    /** OpenGL 约定的法线贴图，Y 正向朝上，内部转换为八面体编码。 */
    public static final int NORMAL_OGL = 3;

    /**
     * 已采用运行时材质着色器所读的双通道半球八面体编码，直接使用。
     * 设 p 为法线的 x、y 分量各自除以全部分量绝对值之和，则每个纹素存储 (p.x + p.y, p.x - p.y)。
     */
    public static final int NORMAL_OTH = 4;

    /** 高度或位移贴图各级采用最大值归约，供分层视差遮蔽映射（POM）使用。 */
    public static final int HEIGHTMAP = 5;

    private TexturePurpose() {}
}
