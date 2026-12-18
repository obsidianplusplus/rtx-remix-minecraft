/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** 将原版末地传送门与折跃门的多层星空着色器烘焙成可平铺纹理。 */
final class EndPortalSurface {

    static final ResourceLocation PORTAL_TEXTURE_ID =
            ResourceIds.fromNamespaceAndPath("rtxremix", "end_portal_surface");
    static final ResourceLocation GATEWAY_TEXTURE_ID =
            ResourceIds.fromNamespaceAndPath("rtxremix", "end_gateway_surface");
    static final Optional<ResourceLocation> PORTAL_TEXTURE = Optional.of(PORTAL_TEXTURE_ID);
    static final Optional<ResourceLocation> GATEWAY_TEXTURE = Optional.of(GATEWAY_TEXTURE_ID);

    /** 末地传送门着色器使用的层数。 */
    static final int PORTAL_LAYERS = 15;
    /** 末地折跃门着色器使用的层数。 */
    static final int GATEWAY_LAYERS = 16;

    /** 水平面两个方向以及竖直面水平方向上每个平铺单元覆盖的方块数。 */
    static final int TILE_BLOCKS = 48;
    /** 竖直面上每个单元覆盖的高度，用来模拟原版按窗口比例拉伸的星空。 */
    static final int SIDE_TILE_HEIGHT_BLOCKS = TILE_BLOCKS * 9 / 16;
    /** 平铺单元覆盖的原版屏幕宽度数，取两倍宽度可降低格点舍入误差。 */
    static final int SCREENS_PER_TILE = 2;
    /** 纹理边长，折合每个方块约 43 个纹素。 */
    static final int TILE_SIZE = 2048;
    /** 无反射表面的自发光强度，保持原版传送门偏暗的背景。 */
    static final float EMISSIVE_INTENSITY = 4.0f;
    /** 压低作为自发光显示时过强的饱和度。 */
    static final float DESATURATION = 0.3f;

    private static final ResourceLocation SKY_TEXTURE =
            ResourceIds.withDefaultNamespace("textures/environment/end_sky.png");
    private static final ResourceLocation PORTAL_TEXTURE_SOURCE =
            ResourceIds.withDefaultNamespace("textures/entity/end_portal.png");

    /** 原版传送门片元着色器的 RGB 三元组。 */
    private static final float[] COLORS = {
            0.022087f, 0.098399f, 0.110818f,
            0.011892f, 0.095924f, 0.089485f,
            0.027636f, 0.101689f, 0.100326f,
            0.046564f, 0.109883f, 0.114838f,
            0.064901f, 0.117696f, 0.097189f,
            0.063761f, 0.086895f, 0.123646f,
            0.084817f, 0.111994f, 0.166380f,
            0.097489f, 0.154120f, 0.091064f,
            0.106152f, 0.131144f, 0.195191f,
            0.097721f, 0.110188f, 0.187229f,
            0.133516f, 0.138278f, 0.148582f,
            0.070006f, 0.243332f, 0.235792f,
            0.196766f, 0.142899f, 0.214696f,
            0.047281f, 0.315338f, 0.321970f,
            0.204675f, 0.390010f, 0.302066f,
            0.080955f, 0.314821f, 0.661491f
    };

    /** 各层的格点步长，从第零项开始。 */
    private static final int[][] LATTICE = new int[GATEWAY_LAYERS][];
    static {
        for (int i = 0; i < GATEWAY_LAYERS; i++) {
            LATTICE[i] = layerLattice(i + 1);
        }
    }

    /** 从顶行开始按行排列的 0xRRGGBB 像素。 */
    record Image(int[] rgb, int width, int height) {}

    /** 按表面标识记录尚未交付的烘焙任务，仅渲染线程可访问此表。 */
    private final Map<ResourceLocation, CompletableFuture<byte[]>> bakes = new HashMap<>();

    static boolean isSurfaceTexture(ResourceLocation textureId) {
        return PORTAL_TEXTURE_ID.equals(textureId) || GATEWAY_TEXTURE_ID.equals(textureId);
    }

    /** 返回烘焙完成的正方形 RGBA 纹理。首次请求启动烘焙，未完成时返回空值。 */
    byte[] poll(ResourceLocation surfaceId, ResourceManager resources) {
        CompletableFuture<byte[]> bake = bakes.computeIfAbsent(surfaceId, id -> {
            int layers = GATEWAY_TEXTURE_ID.equals(id) ? GATEWAY_LAYERS : PORTAL_LAYERS;
            return CompletableFuture.supplyAsync(() -> desaturate(bake(
                    read(resources, SKY_TEXTURE), read(resources, PORTAL_TEXTURE_SOURCE),
                    layers, TILE_SIZE), DESATURATION));
        });
        if (!bake.isDone()) return null;
        bakes.remove(surfaceId);
        try {
            return bake.get();
        } catch (ExecutionException | CompletionException e) {
            throw new IllegalStateException("Could not bake " + surfaceId, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** 资源重载时清空所有烘焙结果。 */
    void clear() {
        bakes.clear();
    }

    private static Image read(ResourceManager resources, ResourceLocation id) {
        Resource resource = resources.getResource(id)
                .orElseThrow(() -> new IllegalStateException("Missing texture " + id));
        try (InputStream in = resource.open(); NativeImage image = NativeImage.read(in)) {
            int width = image.getWidth();
            int height = image.getHeight();
            int[] rgb = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int abgr = net.minecraft.util.ARGB.toABGR(image.getPixel(x, y));
                    rgb[y * width + x] = ((abgr & 0xFF) << 16) | (abgr & 0xFF00) | ((abgr >> 16) & 0xFF);
                }
            }
            return new Image(rgb, width, height);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + id, e);
        }
    }

    /** 计算各层在整个单元上的整数格点步长，保证相邻单元的边界连续。 */
    static int[] layerLattice(int layer) {
        double scale = (4.5 - layer / 4.0) * SCREENS_PER_TILE;
        // 先用整数运算将约两百万度的原始角度约至一周内，避免浮点精度丢失。
        double angle = Math.toRadians((layer * layer * 4321 + layer * 9) * 2 % 360);
        return new int[] {
                (int) Math.round(scale * Math.cos(angle)),
                (int) Math.round(scale * Math.sin(angle))
        };
    }

    /** 与原版片元着色器一样，将各层按最近邻重复采样后累加。 */
    static byte[] bake(Image sky, Image portal, int layers, int size) {
        byte[] rgba = new byte[size * size * 4];
        for (int py = 0; py < size; py++) {
            double y = (py + 0.5) / size;
            for (int px = 0; px < size; px++) {
                int rgb = shade(sky, portal, layers, (px + 0.5) / size, y);
                int o = (py * size + px) * 4;
                rgba[o] = (byte) (rgb >> 16);
                rgba[o + 1] = (byte) (rgb >> 8);
                rgba[o + 2] = (byte) rgb;
                rgba[o + 3] = (byte) 0xFF;
            }
        }
        return rgba;
    }

    /** 返回周期坐标对应的 0xRRGGBB 颜色，单元范围为 [0, 1)。 */
    static int shade(Image sky, Image portal, int layers, double x, double y) {
        int skyTexel = sample(sky, x * SCREENS_PER_TILE, y * SCREENS_PER_TILE);
        float r = channel(skyTexel, 16) * COLORS[0];
        float g = channel(skyTexel, 8) * COLORS[1];
        float b = channel(skyTexel, 0) * COLORS[2];
        for (int i = 0; i < layers; i++) {
            int a = LATTICE[i][0];
            int c = LATTICE[i][1];
            // 以游戏时间零点的偏移量烘焙，固定原本随时间滚动的垂直分量。
            double offsetX = 0.5 * (17.0 / (i + 1)) + 0.25;
            int texel = sample(portal, a * x - c * y + offsetX, c * x + a * y + 0.25);
            r += channel(texel, 16) * COLORS[i * 3];
            g += channel(texel, 8) * COLORS[i * 3 + 1];
            b += channel(texel, 0) * COLORS[i * 3 + 2];
        }
        return (unorm(r) << 16) | (unorm(g) << 8) | unorm(b);
    }

    /** 将不透明像素按指定比例向 Rec. 709 亮度混合，原地修改并返回该数组。 */
    static byte[] desaturate(byte[] rgba, float amount) {
        for (int o = 0; o < rgba.length; o += 4) {
            int r = rgba[o] & 0xFF;
            int g = rgba[o + 1] & 0xFF;
            int b = rgba[o + 2] & 0xFF;
            float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            rgba[o] = (byte) Math.round(r + (luma - r) * amount);
            rgba[o + 1] = (byte) Math.round(g + (luma - g) * amount);
            rgba[o + 2] = (byte) Math.round(b + (luma - b) * amount);
        }
        return rgba;
    }

    private static int sample(Image image, double u, double v) {
        int x = Math.min((int) ((u - Math.floor(u)) * image.width()), image.width() - 1);
        int y = Math.min((int) ((v - Math.floor(v)) * image.height()), image.height() - 1);
        return image.rgb()[y * image.width() + x];
    }

    private static float channel(int rgb, int shift) {
        return ((rgb >> shift) & 0xFF) / 255.0f;
    }

    private static int unorm(float value) {
        return Math.round(Math.min(Math.max(value, 0.0f), 1.0f) * 255.0f);
    }
}
