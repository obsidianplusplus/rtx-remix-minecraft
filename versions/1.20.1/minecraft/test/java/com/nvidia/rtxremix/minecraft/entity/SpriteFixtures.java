/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;

/** 创建带有指定图集矩形的原版精灵，用于验证图集键和纹理坐标。 */
final class SpriteFixtures {
    private static final ResourceLocation ATLAS = ResourceIds.fromNamespaceAndPath("minecraft", "textures/atlas/test.png");

    private SpriteFixtures() {}

    static SpriteContents contents(ResourceLocation id, NativeImage image) {
        return new SpriteContents(id, new FrameSize(image.getWidth(), image.getHeight()), image,
                AnimationMetadataSection.EMPTY);
    }

    static TextureAtlasSprite sprite(int x, int y, int size, int atlasSize) {
        SpriteContents contents = contents(
                ResourceIds.fromNamespaceAndPath("minecraft", "test/" + x + "_" + y),
                new NativeImage(size, size, false));
        // 通过匿名子类调用受保护的构造方法，每次模拟一次新的图集拼接。
        TextureAtlasSprite sprite = new TextureAtlasSprite(ATLAS, contents, atlasSize, atlasSize, x, y) {};
        // 构造时已记录矩形，测试不会访问像素，可以立即释放堆外内存。
        contents.close();
        return sprite;
    }
}
