/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import java.nio.ByteBuffer;

/**
 * 在 CPU 上镜像字形图集页。原版首次绘制字形时上传到显存的指定槽位，
 * 返回后就可能释放源图像，只有 GL 纹理保留完整页面。Remix 的文字材质需要整页像素，
 * 所以字形图集在上传期间开启捕获，原生图像和 GL 状态管理器的上传钩子同步复制相同区域。
 *
 * <p>镜像保存着色器实际读取的结果。彩色页按 {@code glTexSubImage2D} 的 RGBA8 转换方式处理，
 * 缺失的颜色分量补零，缺失的透明度按完全不透明处理。强度页是 R8 纹理，
 * 原版以 {@code .rrrr} 采样，因此将红色通道复制到全部四个通道。
 * 上传和 {@link #data()} 的读取都只在渲染线程运行，页面与捕获状态无须加锁。
 */
public final class GlyphPageMirror {

    /** 原版字形图集固定的页边长，槽位及纹理坐标均以此为准。 */
    public static final int PAGE_SIZE = 256;
    private static final int CHANNELS = 4;

    /** 由字形图集纹理实现，使调用方能够从纹理对象找到对应页镜像。 */
    public interface Owner {
        GlyphPageMirror rtxremix$glyphPageMirror();
    }

    /** 所有页面共用递增序列，保证字体重载后即使复用同一纹理标识，新页的版本也高于旧页。 */
    private static long nextVersion = 1L;
    private static GlyphPageMirror uploadTarget;

    private final boolean intensity;
    private final byte[] data = new byte[PAGE_SIZE * PAGE_SIZE * CHANNELS];
    private long version;

    /** 强度页采用单通道 R8 数据，读取时将其解释为覆盖率，区别于含颜色的字形。 */
    public GlyphPageMirror(boolean intensity) {
        this.intensity = intensity;
    }

    /** 按 RGBA 紧密排列的正方形页面，上传时原地更新。 */
    public byte[] data() {
        return data;
    }

    /** 每上传一个字形就推进一次，首次上传前为零。 */
    public long version() {
        return version;
    }

    /**
     * 将一次上传的字形写入图集页。
     *
     * @param x 槽位起始列，单位为像素
     * @param y 槽位起始行，单位为像素
     * @param width 上传区域宽度，单位为像素
     * @param height 上传区域高度，单位为像素
     * @param channels 每个源像素的字节数，按 GL 的红、绿、蓝、透明度顺序排列
     * @param src 定位在上传区域首个像素处的源字节缓冲区
     * @param srcRowPitch 相邻源行之间的字节间距
     * @throws IllegalArgumentException 上传区域越出页面时抛出
     */
    public void blit(int x, int y, int width, int height, int channels, ByteBuffer src, int srcRowPitch) {
        if (x < 0 || y < 0 || width < 0 || height < 0
                || x + width > PAGE_SIZE || y + height > PAGE_SIZE) {
            throw new IllegalArgumentException("glyph " + width + "x" + height + " at " + x + "," + y
                    + " does not fit a " + PAGE_SIZE + "x" + PAGE_SIZE + " page");
        }
        int srcRow = src.position();
        for (int row = 0; row < height; row++, srcRow += srcRowPitch) {
            int s = srcRow;
            int d = ((y + row) * PAGE_SIZE + x) * CHANNELS;
            for (int col = 0; col < width; col++, s += channels, d += CHANNELS) {
                int r = src.get(s) & 0xFF;
                int g = channels > 1 ? src.get(s + 1) & 0xFF : 0;
                int b = channels > 2 ? src.get(s + 2) & 0xFF : 0;
                int a = channels > 3 ? src.get(s + 3) & 0xFF : 0xFF;
                if (intensity) {
                    g = r;
                    b = r;
                    a = r;
                }
                data[d] = (byte) r;
                data[d + 1] = (byte) g;
                data[d + 2] = (byte) b;
                data[d + 3] = (byte) a;
            }
        }
        version = nextVersion++;
    }

    // 字形上传范围。

    /** 将指定页标记为即将开始的字形上传目标。 */
    public static void beginUpload(GlyphPageMirror page) {
        uploadTarget = page;
    }

    public static void endUpload() {
        uploadTarget = null;
    }

    /** 获取当前字形上传目标，未上传时返回空值。 */
    public static GlyphPageMirror uploadTarget() {
        return uploadTarget;
    }
}
