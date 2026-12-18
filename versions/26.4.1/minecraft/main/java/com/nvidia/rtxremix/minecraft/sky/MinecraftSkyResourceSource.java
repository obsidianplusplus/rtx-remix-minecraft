/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.sky;

import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.minecraft.texture.MinecraftBlockAtlasSource;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.MoonPhase;

/** 读取本次资源重载提供的太阳、八张独立月相图和原版星空位置。 */
public final class MinecraftSkyResourceSource implements SkyResourceSource {
    private final Path home;
    private static float[] stars = new float[0];

    public MinecraftSkyResourceSource(Path home) { this.home = home; }

    @Override
    public String overcastTexturePath() {
        return home.resolve("textures/overcast_thunderstorm_bc6u.dds").toString();
    }

    private static NativeImage open(String name) throws IOException {
        var id = Identifier.withDefaultNamespace("textures/environment/celestial/" + name + ".png");
        try (var stream = Minecraft.getInstance().getResourceManager().open(id)) {
            return NativeImage.read(stream);
        }
    }

    @Override
    public Image loadSunTexture() throws IOException {
        try (NativeImage image = open("sun")) {
            int w = image.getWidth(), h = image.getHeight();
            byte[] data = new byte[w * h * 4];
            copy(data, w, 0, 0, image);
            return new Image(data, w, h);
        }
    }

    @Override
    public Image loadMoonTexture() throws IOException {
        Image sheet = null;
        for (MoonPhase phase : MoonPhase.values()) {
            try (NativeImage image = open("moon/" + phase.getSerializedName())) {
                int w = image.getWidth(), h = image.getHeight();
                if (sheet == null) sheet = new Image(new byte[w * h * 32], w * 4, h * 2);
                if (sheet.width != w * 4 || sheet.height != h * 2) {
                    throw new IOException("月相纹理尺寸不一致");
                }
                copy(sheet.rgba, sheet.width, phase.index() % 4 * w, phase.index() / 4 * h, image);
            }
        }
        return sheet;
    }

    private static void copy(byte[] data, int stride, int x, int y, NativeImage image) {
        for (int row = 0; row < image.getHeight(); row++) {
            for (int col = 0; col < image.getWidth(); col++) {
                MinecraftBlockAtlasSource.writePixel(data, ((y + row) * stride + x + col) * 4,
                        image.getPixel(col, row));
            }
        }
    }

    public static void captureStars(ByteBuffer vertices) {
        var buffer = vertices.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer();
        float[] positions = new float[buffer.remaining()];
        buffer.get(positions);
        stars = positions;
    }

    @Override public float[] copyStarVertices() { return stars.clone(); }
}
