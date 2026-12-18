/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** 按 LabPBR 规范将 _n 和 _s 纹理转换为 Remix 材质通道，参见 https://shaderlabs.org/wiki/LabPBR_Material_Standard 。 */
public final class LabPBRConverter {

    /** 地形和实体共用的扩散剖面数值范围。 */
    public static final float DIFFUSION_SSS_RADIUS_SCALE = 100.0f;
    public static final float DIFFUSION_SSS_MAX_SAMPLE_RADIUS = 32.0f;

    /** 不依赖加载器的 ABGR 打包像素访问接口。 */
    public interface PixelImage {
        int width();
        int height();
        int color(int x, int y);
    }

    private LabPBRConverter() {}

    // 逐像素转换，整数范围为 0 至 255。

    private static int smoothnessToRoughness(int s) {
        double lin = 1.0 - s / 255.0;
        return clamp255((int) (lin * lin * 255.0));
    }

    private static int f0ToMetallic(int g) { return g >= 230 ? 255 : 0; }

    private static int sssIntensity(int b) { return b >= 65 ? clamp255((b - 65) * 255 / 190) : 0; }

    // 从原生图像的 ABGR 像素构建图集。

    /** 将 _n 法线写入指定的 RGBA8 图集区域，并按规范由 X、Y 重建 Z 分量。 */
    public static void blitNormal(byte[] dst, int atlasW, PixelImage n, int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int abgr = n.color(x % n.width(), y % n.height());
                int nr = abgr & 0xFF;
                int ng = (abgr >> 8) & 0xFF;
                double nx = (nr / 255.0) * 2.0 - 1.0;
                double ny = (ng / 255.0) * 2.0 - 1.0;
                double nz = Math.sqrt(Math.max(0, 1.0 - nx * nx - ny * ny));
                int idx = ((oy + y) * atlasW + (ox + x)) * 4;
                dst[idx]     = (byte) nr;
                dst[idx + 1] = (byte) ng;
                dst[idx + 2] = (byte) clamp255((int) (nz * 255.0));
                dst[idx + 3] = (byte) 255;
            }
        }
    }

    /** 将 _n 蓝色通道的环境遮蔽原地乘入 RGBA 底色。零表示完全遮蔽，255 表示无遮挡。 */
    public static void applyAO(byte[] albedoRGBA, int atlasW, PixelImage n, int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = n.color(x % n.width(), y % n.height());
                int ao = (abgr >> 16) & 0xFF;
                int idx = ((oy + y) * atlasW + (ox + x)) * 4;
                albedoRGBA[idx]     = (byte) ((albedoRGBA[idx]     & 0xFF) * ao / 255);
                albedoRGBA[idx + 1] = (byte) ((albedoRGBA[idx + 1] & 0xFF) * ao / 255);
                albedoRGBA[idx + 2] = (byte) ((albedoRGBA[idx + 2] & 0xFF) * ao / 255);
            }
    }

    /** 将 _n 的透明度通道作为高度写入 R8 图集。 */
    public static void blitHeight(byte[] dst, int atlasW, PixelImage n, int ox, int oy, int w, int h) {
        blitR8(dst, atlasW, n, ox, oy, w, h, 24); // 透明度通道所在的位偏移。
    }

    /** 读取 _s 红色通道的感知平滑度，转换为线性粗糙度并写入 R8 图集。 */
    public static void blitRoughness(byte[] dst, int atlasW, PixelImage s, int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = s.color(x % s.width(), y % s.height());
                dst[(oy + y) * atlasW + (ox + x)] = (byte) smoothnessToRoughness(abgr & 0xFF);
            }
    }

    /** 根据 _s 绿色通道计算金属度并写入 R8 图集。 */
    public static void blitMetallic(byte[] dst, int atlasW, PixelImage s, int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = s.color(x % s.width(), y % s.height());
                dst[(oy + y) * atlasW + (ox + x)] = (byte) f0ToMetallic((abgr >> 8) & 0xFF);
            }
    }

    /** 将 _s 蓝色通道中的次表面散射强度写入 RGBA8，RGB 取相同强度，透明度为 255。运行时按 RGB 读取半径，使用 R8 会导致只有红色通道参与散射。 */
    public static void blitSSS(byte[] dst, int atlasW, PixelImage s, int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = s.color(x % s.width(), y % s.height());
                byte val = (byte) sssIntensity((abgr >> 16) & 0xFF);
                int idx = ((oy + y) * atlasW + (ox + x)) * 4;
                dst[idx] = val; dst[idx + 1] = val; dst[idx + 2] = val;
                dst[idx + 3] = (byte) 255;
            }
    }

    /** 从 _sss 纹理读取显式指定的次表面单次散射反照率。 */
    public static void blitSingleScatteringAlbedo(byte[] dst, int atlasW, PixelImage sss,
                                                  int ox, int oy, int w, int h) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = sss.color(x % sss.width(), y % sss.height());
                int idx = ((oy + y) * atlasW + (ox + x)) * 4;
                dst[idx]     = (byte) (abgr & 0xFF);
                dst[idx + 1] = (byte) ((abgr >> 8) & 0xFF);
                dst[idx + 2] = (byte) ((abgr >> 16) & 0xFF);
                dst[idx + 3] = (byte) 255;
            }
    }

    /** 从现有底色构建默认的单次散射反照率图集。 */
    public static byte[] createSingleScatteringAlbedoFallback(byte[] albedoRGBA) {
        return Arrays.copyOf(albedoRGBA, albedoRGBA.length);
    }

    /** 逐像素计算自发光底色。当 _s 透明度小于 255 时用透明度除以 254 作为发光因子，否则使用回退值。方块图集传入零，避免原版方块亮度自动变成自发光。 */
    public static void blitEmissive(byte[] dst, int atlasW, byte[] albedoRGBA,
                                     PixelImage s, int ox, int oy, int w, int h,
                                     float fallbackFactor) {
        blitEmissive(dst, atlasW, albedoRGBA, s, ox, oy, w, h, fallbackFactor, 1.0f);
    }

    /** 对资源包指定的发光因子乘以增益并限幅到 1，动画和初次构建采用同一增益。 */
    public static void blitEmissive(byte[] dst, int atlasW, byte[] albedoRGBA,
                                     PixelImage s, int ox, int oy, int w, int h,
                                     float fallbackFactor, float gain) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                float factor;
                if (s != null) {
                    int alpha = (s.color(x % s.width(), y % s.height()) >> 24) & 0xFF;
                    factor = (alpha < 255) ? Math.min(1.0f, alpha / 254.0f * gain) : fallbackFactor;
                } else {
                    factor = fallbackFactor;
                }
                int ai = ((oy + y) * atlasW + (ox + x)) * 4;
                dst[ai]     = (byte) clamp255((int) ((albedoRGBA[ai] & 0xFF) * factor));
                dst[ai + 1] = (byte) clamp255((int) ((albedoRGBA[ai + 1] & 0xFF) * factor));
                dst[ai + 2] = (byte) clamp255((int) ((albedoRGBA[ai + 2] & 0xFF) * factor));
                dst[ai + 3] = (byte) (factor > 0 ? 255 : 0);
            }
    }

    // 动画更新辅助方法，直接读取原生图像上传的像素并生成当前帧补丁。

    /** 按实际行跨度读取直接缓冲区中的 RGBA8 底色，应用预先计算的环境遮蔽。 */
    public static void applyAOToPatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            byte[] aoTable, int aoW, int aoH,
            int w, int h) {
        applyAOToPatch(dst, dstRowPitch, src, srcRowPitch, aoTable, aoW, aoH, 0, 0, w, h);
    }

    public static void applyAOToPatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            byte[] aoTable, int aoW, int aoH,
            int aoX, int aoY,
            int w, int h) {
        for (int y = 0; y < h; y++) {
            int sRow = y * srcRowPitch;
            int dRow = y * dstRowPitch;
            int aoRow = wrapNonNegative(aoY + y, aoH) * aoW;
            for (int x = 0; x < w; x++) {
                int ao = aoTable[aoRow + wrapNonNegative(aoX + x, aoW)] & 0xFF;
                int si = sRow + x * 4;
                int di = dRow + x * 4;
                dst[di]     = (byte) ((src.get(si)     & 0xFF) * ao / 255);
                dst[di + 1] = (byte) ((src.get(si + 1) & 0xFF) * ao / 255);
                dst[di + 2] = (byte) ((src.get(si + 2) & 0xFF) * ao / 255);
                dst[di + 3] = src.get(si + 3);
            }
        }
    }

    /** 没有配套 LabPBR 数据时原样复制 RGBA8 像素。 */
    public static void copyAlbedoPatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            int w, int h) {
        int rowBytes = w * 4;
        for (int y = 0; y < h; y++) {
            int sOff = y * srcRowPitch;
            int dOff = y * dstRowPitch;
            for (int i = 0; i < rowBytes; i++) {
                dst[dOff + i] = src.get(sOff + i);
            }
        }
    }

    /**
     * 根据动画帧底色和可选的 {@code _s.alpha} 表生成 RGBA8 自发光补丁。
     * 小于 255 的掩码值除以 254，否则采用回退因子，与静态图集保持一致。
     * 系数为零的纹素将透明度置零，确保远距离采样时仍能正确识别无发光区域。
     *
     * @return 至少有一个发光纹素时返回真，供调用方判断是否提交补丁
     */
    public static boolean buildEmissivePatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            byte[] sAlphaTable, int sW, int sH,
            int w, int h,
            float fallbackFactor) {
        return buildEmissivePatch(dst, dstRowPitch, src, srcRowPitch,
                sAlphaTable, sW, sH, 0, 0, w, h, fallbackFactor);
    }

    public static boolean buildEmissivePatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            byte[] sAlphaTable, int sW, int sH,
            int maskX, int maskY,
            int w, int h,
            float fallbackFactor) {
        return buildEmissivePatch(dst, dstRowPitch, src, srcRowPitch,
                sAlphaTable, sW, sH, maskX, maskY, maskX, maskY, 0.0f,
                w, h, fallbackFactor);
    }

    public static boolean buildEmissivePatch(
            byte[] dst, int dstRowPitch,
            ByteBuffer src, int srcRowPitch,
            byte[] sAlphaTable, int sW, int sH,
            int maskX, int maskY,
            int nextMaskX, int nextMaskY,
            float nextMaskBlend,
            int w, int h,
            float fallbackFactor) {
        boolean anyEmission = false;
        float nextBlend = Math.max(0.0f, Math.min(1.0f, nextMaskBlend));
        float currentBlend = 1.0f - nextBlend;
        for (int y = 0; y < h; y++) {
            int sRow = y * srcRowPitch;
            int dRow = y * dstRowPitch;
            int saRow = (sAlphaTable != null) ? wrapNonNegative(maskY + y, sH) * sW : 0;
            int nextSaRow = (sAlphaTable != null) ? wrapNonNegative(nextMaskY + y, sH) * sW : 0;
            for (int x = 0; x < w; x++) {
                float factor;
                if (sAlphaTable != null) {
                    int alpha = sAlphaTable[saRow + wrapNonNegative(maskX + x, sW)] & 0xFF;
                    factor = emissiveFactorFromSAlpha(alpha, fallbackFactor);
                    if (nextBlend > 0.0f) {
                        int nextAlpha = sAlphaTable[nextSaRow + wrapNonNegative(nextMaskX + x, sW)] & 0xFF;
                        float nextFactor = emissiveFactorFromSAlpha(nextAlpha, fallbackFactor);
                        factor = factor * currentBlend + nextFactor * nextBlend;
                    }
                } else {
                    factor = fallbackFactor;
                }
                int si = sRow + x * 4;
                int di = dRow + x * 4;
                int r = src.get(si)     & 0xFF;
                int g = src.get(si + 1) & 0xFF;
                int b = src.get(si + 2) & 0xFF;
                dst[di]     = (byte) clamp255((int) (r * factor));
                dst[di + 1] = (byte) clamp255((int) (g * factor));
                dst[di + 2] = (byte) clamp255((int) (b * factor));
                dst[di + 3] = (byte) (factor > 0 ? 255 : 0);
                if (factor > 0) anyEmission = true;
            }
        }
        return anyEmission;
    }

    private static float emissiveFactorFromSAlpha(int alpha, float fallbackFactor) {
        return alpha < 255 ? alpha / 254.0f : fallbackFactor;
    }

    /** 从 _n 的蓝色通道预先生成按行排列的环境遮蔽字节表。 */
    public static byte[] buildAOTable(PixelImage n) {
        int w = n.width(), h = n.height();
        byte[] table = new byte[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                table[y * w + x] = (byte) ((n.color(x, y) >> 16) & 0xFF);
        return table;
    }

    /** 从 _s 的透明度通道预先生成自发光掩码字节表。 */
    public static byte[] buildSAlphaTable(PixelImage s) {
        int w = s.width(), h = s.height();
        byte[] table = new byte[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                table[y * w + x] = (byte) ((s.color(x, y) >> 24) & 0xFF);
        return table;
    }

    /** 按精灵自身的归一化坐标采样内置掩码，将底色与发光强度相乘后写入图集。 */
    public static void blitEmissiveMask(byte[] dst, int atlasW, byte[] albedoRGBA,
                                         int ox, int oy, int w, int h,
                                         BuiltinEmissionPolicy.Mask mask) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                float factor = mask.factor((x + 0.5f) / w, (y + 0.5f) / h);
                int ai = ((oy + y) * atlasW + (ox + x)) * 4;
                dst[ai]     = (byte) clamp255((int) ((albedoRGBA[ai] & 0xFF) * factor));
                dst[ai + 1] = (byte) clamp255((int) ((albedoRGBA[ai + 1] & 0xFF) * factor));
                dst[ai + 2] = (byte) clamp255((int) ((albedoRGBA[ai + 2] & 0xFF) * factor));
                dst[ai + 3] = (byte) (factor > 0 ? 255 : 0);
            }
    }

    /** 对单个上传的动画帧执行与静态精灵相同的内置自发光掩码处理。 */
    public static void buildEmissiveMaskPatch(byte[] dst, int dstRowPitch,
                                              ByteBuffer src, int srcRowPitch,
                                              int w, int h, BuiltinEmissionPolicy.Mask mask) {
        for (int y = 0; y < h; y++) {
            int sRow = y * srcRowPitch;
            int dRow = y * dstRowPitch;
            for (int x = 0; x < w; x++) {
                float factor = mask.factor((x + 0.5f) / w, (y + 0.5f) / h);
                int si = sRow + x * 4;
                int di = dRow + x * 4;
                dst[di]     = (byte) clamp255((int) ((src.get(si)     & 0xFF) * factor));
                dst[di + 1] = (byte) clamp255((int) ((src.get(si + 1) & 0xFF) * factor));
                dst[di + 2] = (byte) clamp255((int) ((src.get(si + 2) & 0xFF) * factor));
                dst[di + 3] = (byte) (factor > 0 ? 255 : 0);
            }
        }
    }

    /** 原地缩放 _s 透明度表中的发光强度。保留 255 表示无发光数据，实际强度不得超过 254。 */
    public static byte[] applyEmissionGain(byte[] sAlphaTable, float gain) {
        if (sAlphaTable == null || gain == 1.0f) return sAlphaTable;
        for (int i = 0; i < sAlphaTable.length; i++) {
            int alpha = sAlphaTable[i] & 0xFF;
            if (alpha < 255) {
                sAlphaTable[i] = (byte) Math.min(254, Math.round(alpha * gain));
            }
        }
        return sAlphaTable;
    }

    public static byte[] buildSRoughnessTable(PixelImage s) {
        int w = s.width(), h = s.height();
        byte[] table = new byte[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                table[y * w + x] = (byte) smoothnessToRoughness(s.color(x, y) & 0xFF);
        return table;
    }

    public static byte[] buildSMetallicTable(PixelImage s) {
        int w = s.width(), h = s.height();
        byte[] table = new byte[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                table[y * w + x] = (byte) f0ToMetallic((s.color(x, y) >> 8) & 0xFF);
        return table;
    }

    public static byte[] buildSSssTable(PixelImage s) {
        int w = s.width(), h = s.height();
        byte[] table = new byte[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                table[y * w + x] = (byte) sssIntensity((s.color(x, y) >> 16) & 0xFF);
        return table;
    }

    public static void buildR8Patch(
            byte[] dst, int dstRowPitch,
            byte[] valueTable, int tableW, int tableH,
            int valueX, int valueY,
            int nextValueX, int nextValueY,
            float nextValueBlend,
            int w, int h) {
        float nextBlend = Math.max(0.0f, Math.min(1.0f, nextValueBlend));
        float currentBlend = 1.0f - nextBlend;
        for (int y = 0; y < h; y++) {
            int dRow = y * dstRowPitch;
            int row = wrapNonNegative(valueY + y, tableH) * tableW;
            int nextRow = wrapNonNegative(nextValueY + y, tableH) * tableW;
            for (int x = 0; x < w; x++) {
                int value = valueTable[row + wrapNonNegative(valueX + x, tableW)] & 0xFF;
                if (nextBlend > 0.0f) {
                    int nextValue = valueTable[nextRow + wrapNonNegative(nextValueX + x, tableW)] & 0xFF;
                    value = Math.round(value * currentBlend + nextValue * nextBlend);
                }
                dst[dRow + x] = (byte) value;
            }
        }
    }

    public static void buildSssPatch(
            byte[] dst, int dstRowPitch,
            byte[] sssTable, int tableW, int tableH,
            int valueX, int valueY,
            int nextValueX, int nextValueY,
            float nextValueBlend,
            int w, int h) {
        float nextBlend = Math.max(0.0f, Math.min(1.0f, nextValueBlend));
        float currentBlend = 1.0f - nextBlend;
        for (int y = 0; y < h; y++) {
            int dRow = y * dstRowPitch;
            int row = wrapNonNegative(valueY + y, tableH) * tableW;
            int nextRow = wrapNonNegative(nextValueY + y, tableH) * tableW;
            for (int x = 0; x < w; x++) {
                int value = sssTable[row + wrapNonNegative(valueX + x, tableW)] & 0xFF;
                if (nextBlend > 0.0f) {
                    int nextValue = sssTable[nextRow + wrapNonNegative(nextValueX + x, tableW)] & 0xFF;
                    value = Math.round(value * currentBlend + nextValue * nextBlend);
                }
                int di = dRow + x * 4;
                byte packed = (byte) value;
                dst[di] = packed;
                dst[di + 1] = packed;
                dst[di + 2] = packed;
                dst[di + 3] = (byte) 255;
            }
        }
    }

    /** 检查 _s 蓝色通道中是否有像素包含次表面散射数据，阈值为 65。 */
    public static boolean hasSSSData(PixelImage s) {
        for (int y = 0; y < s.height(); y++)
            for (int x = 0; x < s.width(); x++)
                if (((s.color(x, y) >> 16) & 0xFF) >= 65) return true;
        return false;
    }

    /** 检查 _s 透明度通道中的自发光数据。0 至 254 表示强度，255 表示无发光数据。 */
    public static boolean hasEmissiveData(PixelImage s) {
        for (int y = 0; y < s.height(); y++)
            for (int x = 0; x < s.width(); x++)
                if (((s.color(x, y) >> 24) & 0xFF) < 255) return true;
        return false;
    }

    // 辅助方法。

    private static void blitR8(byte[] dst, int atlasW, PixelImage img,
                               int ox, int oy, int w, int h, int shift) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int abgr = img.color(x % img.width(), y % img.height());
                dst[(oy + y) * atlasW + (ox + x)] = (byte) ((abgr >> shift) & 0xFF);
            }
    }

    private static int clamp255(int v) { return Math.max(0, Math.min(255, v)); }

    private static int wrapNonNegative(int value, int size) {
        return value % size;
    }
}
