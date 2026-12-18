/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** 直接对图集边界插值，避免旧版本把归一化坐标误当作 0 至 16 的像素坐标。 */
public final class SpriteCoordinates {
    private SpriteCoordinates() {}

    public static float u(TextureAtlasSprite sprite, float u) {
        return sprite.getU0() + (sprite.getU1() - sprite.getU0()) * u;
    }

    public static float v(TextureAtlasSprite sprite, float v) {
        return sprite.getV0() + (sprite.getV1() - sprite.getV0()) * v;
    }
}
