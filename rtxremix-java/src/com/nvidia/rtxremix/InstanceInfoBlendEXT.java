/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 控制纹理颜色与顶点颜色混合方式的实例扩展。所有混合因子、混合操作和比较操作均使用 Vulkan 枚举值
 * （VkBlendFactor、VkBlendOp、VkCompareOp）。
 */
public class InstanceInfoBlendEXT {

    // 比较操作 VkCompareOp。
    public static final int VK_COMPARE_OP_NEVER            = 0;
    public static final int VK_COMPARE_OP_LESS             = 1;
    public static final int VK_COMPARE_OP_EQUAL            = 2;
    public static final int VK_COMPARE_OP_LESS_OR_EQUAL    = 3;
    public static final int VK_COMPARE_OP_GREATER          = 4;
    public static final int VK_COMPARE_OP_NOT_EQUAL        = 5;
    public static final int VK_COMPARE_OP_GREATER_OR_EQUAL = 6;
    public static final int VK_COMPARE_OP_ALWAYS           = 7;

    // 混合因子 VkBlendFactor。
    public static final int VK_BLEND_FACTOR_ZERO                = 0;
    public static final int VK_BLEND_FACTOR_ONE                 = 1;
    public static final int VK_BLEND_FACTOR_SRC_ALPHA           = 6;
    public static final int VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA = 7;

    // 混合操作 VkBlendOp。
    public static final int VK_BLEND_OP_ADD = 0;

    // 纹理参数来源 RtTextureArgSource。
    public static final int RT_TEXTURE_ARG_NONE         = 0;
    public static final int RT_TEXTURE_ARG_TEXTURE      = 1;
    public static final int RT_TEXTURE_ARG_VERTEX_COLOR = 2;
    public static final int RT_TEXTURE_ARG_TFACTOR      = 3;

    // 纹理操作 DxvkRtTextureOperation。
    public static final int RT_TEX_OP_DISABLE         = 0;
    public static final int RT_TEX_OP_SELECT_ARG1     = 1;
    public static final int RT_TEX_OP_SELECT_ARG2     = 2;
    public static final int RT_TEX_OP_MODULATE        = 3;
    public static final int RT_TEX_OP_MODULATE2X      = 4;
    public static final int RT_TEX_OP_MODULATE4X      = 5;
    public static final int RT_TEX_OP_ADD             = 6;
    public static final int RT_TEX_OP_FORCE_MODULATE2X = 7;

    public int alphaTestEnabled = 0;
    public byte alphaTestReferenceValue = 0;
    public int alphaTestCompareOp = VK_COMPARE_OP_ALWAYS;
    public int alphaBlendEnabled = 0;
    public int srcColorBlendFactor = VK_BLEND_FACTOR_ONE;
    public int dstColorBlendFactor = VK_BLEND_FACTOR_ZERO;
    public int colorBlendOp = VK_BLEND_OP_ADD;
    public int textureColorArg1Source = RT_TEXTURE_ARG_TEXTURE;
    public int textureColorArg2Source = RT_TEXTURE_ARG_NONE;
    public int textureColorOperation = RT_TEX_OP_MODULATE;
    public int textureAlphaArg1Source = RT_TEXTURE_ARG_TEXTURE;
    public int textureAlphaArg2Source = RT_TEXTURE_ARG_NONE;
    public int textureAlphaOperation = RT_TEX_OP_SELECT_ARG1;
    public int tFactor = 0xFFFFFFFF;
    public int isTextureFactorBlend = 0;
    public int srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
    public int dstAlphaBlendFactor = VK_BLEND_FACTOR_ZERO;
    public int alphaBlendOp = VK_BLEND_OP_ADD;
    public int writeMask = 0xF;
    public int isVertexColorBakedLighting = 0;

    /** 此扩展缓存在 C 堆上的指针。 */
    public long nativePtr;

    public InstanceInfoBlendEXT() {}

    /**
     * 在 C 堆上创建本扩展的副本并返回其指针。
     * @param chainNext 本扩展之后的 pNext 指针，零表示没有后续扩展
     * @return C 堆上已分配结构的指针
     */
    public long allocNative(long chainNext) {
        nativePtr = allocateCopy(chainNext);
        return nativePtr;
    }

    /** 临时绘制的副本归扩展链所有，不能覆盖调用方缓存的指针。 */
    long allocateCopy(long chainNext) {
        return RemixBridge.allocBlendExt(
                alphaTestEnabled != 0, alphaTestReferenceValue & 0xFF, alphaTestCompareOp,
                alphaBlendEnabled != 0,
                srcColorBlendFactor, dstColorBlendFactor, colorBlendOp,
                textureColorArg1Source, textureColorArg2Source, textureColorOperation,
                textureAlphaArg1Source, textureAlphaArg2Source, textureAlphaOperation,
                tFactor, isTextureFactorBlend != 0,
                srcAlphaBlendFactor, dstAlphaBlendFactor, alphaBlendOp,
                writeMask, isVertexColorBakedLighting != 0,
                chainNext);
    }

    public void freeNative() {
        if (nativePtr != 0) {
            RemixBridge.freeExt(nativePtr);
            nativePtr = 0;
        }
    }

    /**
     * 完全不透明。纹理颜色乘以顶点颜色，不做 alpha 测试或混合。
     */
    public static InstanceInfoBlendEXT textureTimesVertexColor() {
        InstanceInfoBlendEXT ext = new InstanceInfoBlendEXT();
        ext.textureColorArg1Source = RT_TEXTURE_ARG_TEXTURE;
        ext.textureColorArg2Source = RT_TEXTURE_ARG_VERTEX_COLOR;
        ext.textureColorOperation = RT_TEX_OP_MODULATE;
        ext.textureAlphaArg1Source = RT_TEXTURE_ARG_TEXTURE;
        ext.textureAlphaArg2Source = RT_TEXTURE_ARG_VERTEX_COLOR;
        ext.textureAlphaOperation = RT_TEX_OP_MODULATE;
        return ext;
    }

    /**
     * 镂空材质。纹理颜色乘以顶点颜色，alpha 必须大于参考值（GREATER），不启用 alpha 混合。
     */
    public static InstanceInfoBlendEXT textureTimesVertexColorAlphaTest(int referenceValue) {
        InstanceInfoBlendEXT ext = textureTimesVertexColor();
        ext.alphaTestEnabled = 1;
        ext.alphaTestCompareOp = VK_COMPARE_OP_GREATER;
        ext.alphaTestReferenceValue = (byte) referenceValue;
        return ext;
    }

    /**
     * 透明混合。纹理颜色乘以顶点颜色，alpha 必须大于参考值（GREATER），采用标准混合因子 SRC_ALPHA 和 ONE_MINUS_SRC_ALPHA。
     */
    public static InstanceInfoBlendEXT textureTimesVertexColorAlphaBlend(int alphaTestRef) {
        InstanceInfoBlendEXT ext = textureTimesVertexColor();
        ext.alphaTestEnabled = 1;
        ext.alphaTestCompareOp = VK_COMPARE_OP_GREATER;
        ext.alphaTestReferenceValue = (byte) alphaTestRef;
        ext.alphaBlendEnabled = 1;
        ext.srcColorBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA;
        ext.dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        ext.colorBlendOp = VK_BLEND_OP_ADD;
        ext.srcAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
        ext.dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        ext.alphaBlendOp = VK_BLEND_OP_ADD;
        return ext;
    }

    /**
     * 贴花式透明混合层。颜色由纹理颜色乘以顶点颜色得出，不透明度仅来自纹理的 alpha 通道。
     */
    public static InstanceInfoBlendEXT textureTimesVertexColorTextureAlphaBlend(int alphaTestRef) {
        InstanceInfoBlendEXT ext = textureTimesVertexColorAlphaBlend(alphaTestRef);
        ext.textureAlphaArg1Source = RT_TEXTURE_ARG_TEXTURE;
        ext.textureAlphaArg2Source = RT_TEXTURE_ARG_NONE;
        ext.textureAlphaOperation = RT_TEX_OP_SELECT_ARG1;
        return ext;
    }
}
