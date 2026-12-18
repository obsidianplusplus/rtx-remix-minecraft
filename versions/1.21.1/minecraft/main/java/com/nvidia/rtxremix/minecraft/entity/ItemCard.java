/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;

/** 平面物品的正反面和侧壁共用一份预算。超限时整张物品回退到原版几何。 */
final class ItemCard {
    static final ItemCard ORIGINAL = new ItemCard(0, 0, null, null);
    private static final int MAX_QUADS = CapturedEntityGeometry.MAX_VERTICES * 3 / 16;

    final int width;
    final int height;
    final int[] faces;
    // 依次保存左、右、上、下各行或列的半开区间。
    final int[][] walls;

    private ItemCard(int w, int h, int[] faces, int[][] walls) {
        this.width = w;
        this.height = h;
        this.faces = faces;
        this.walls = walls;
    }

    static ItemCard bake(SpriteContents sprite) {
        int w = sprite.width();
        int h = sprite.height();
        boolean[] frame = new boolean[w * h];
        byte[] edges = new byte[w * h];
        sprite.getUniqueFrames().forEach(index -> {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    frame[y * w + x] = !sprite.isTransparent(index, x, y);
                }
            }
            mergeFrame(frame, edges, w, h);
        });
        return build(frame, edges, w, h);
    }

    // 每帧独立判断相邻像素。若先合并不透明区域，会抹掉动画中间出现的边。
    static void mergeFrame(boolean[] frame, byte[] edges, int w, int h) {
        for (int i = 0; i < frame.length; i++) {
            if (!frame[i]) continue;
            int x = i % w;
            edges[i] |= 16;
            if (x == 0 || !frame[i - 1]) edges[i] |= 1;
            if (x == w - 1 || !frame[i + 1]) edges[i] |= 2;
            if (i < w || !frame[i - w]) edges[i] |= 4;
            if (i >= frame.length - w || !frame[i + w]) edges[i] |= 8;
        }
    }

    static ItemCard build(boolean[] opaque, byte[] edges, int w, int h) {
        for (int i = 0; i < opaque.length; i++) opaque[i] = edges[i] != 0;
        int[] faces = RemixCapturingConsumer.opaqueRects(opaque, w, h, MAX_QUADS / 2);
        if (faces == null) return ORIGINAL;
        int remaining = MAX_QUADS - faces.length / 2;
        int[][] walls = new int[2 * (w + h)][];
        IntArrayList runs = new IntArrayList();
        int slot = 0;
        for (int bit = 1; bit <= 8; bit *= 2) {
            boolean horizontal = bit >= 4;
            int length = horizontal ? w : h;
            int stride = horizontal ? 1 : w;
            int lines = horizontal ? h : w;
            for (int line = 0; line < lines; line++, slot++) {
                int start = horizontal ? w * line : line;
                runs.clear();
                boolean open = false;
                for (int pos = 0; pos <= length; pos++) {
                    boolean solid = pos < length && (edges[start + pos * stride] & bit) != 0;
                    if (open == solid) continue;
                    if (solid && --remaining < 0) return ORIGINAL;
                    runs.add(pos);
                    open = solid;
                }
                if (!runs.isEmpty()) walls[slot] = runs.toIntArray();
            }
        }
        return new ItemCard(w, h, faces, walls);
    }

    static boolean isSide(int[] vd, Direction face) {
        if (face.getAxis() == Direction.Axis.Z) return false;
        int axis = face.getAxis() == Direction.Axis.Y ? 1 : 0;
        int corners = 0;
        for (int offset = 0; offset < 32; offset += 8) {
            float z = Float.intBitsToFloat(vd[offset + 2]);
            if (z != RemixCapturingConsumer.CARD_FRONT_Z && z != RemixCapturingConsumer.CARD_BACK_Z) return false;
            if (vd[offset + axis] != vd[axis]) return false;
            int along = 1 - axis;
            int opposite = (offset + 16) % 32;
            if (vd[offset + along] == vd[opposite + along] || vd[offset + 2] == vd[opposite + 2]) return false;
            corners |= 1 << ((vd[offset + along] == vd[along] ? 0 : 1)
                    + (z == RemixCapturingConsumer.CARD_FRONT_Z ? 0 : 2));
        }
        return corners == 15;
    }

    /** 用纹理中心确定采样像素，用空间坐标确定边的朝向，避免不同版本的东西面命名差异。 */
    int[] wall(int[] vd, Direction face, TextureAtlasSprite sprite) {
        boolean horizontal = face.getAxis() == Direction.Axis.Y;
        int axis = horizontal ? 1 : 0;
        float uv = 0f;
        for (int offset = 0; offset < 32; offset += 8) uv += Float.intBitsToFloat(vd[offset + 4 + axis]);
        float base = horizontal ? sprite.getV0() : sprite.getU0();
        float span = (horizontal ? sprite.getV1() : sprite.getU1()) - base;
        int size = horizontal ? height : width;
        int line = (int) Math.floor((uv * 0.25f - base) / span * size);
        if (line < 0 || line >= size) return null;
        float plane = Float.intBitsToFloat(vd[axis]);
        if (horizontal) plane = 1f - plane;
        int side = Math.round(plane * size) - line;
        if (side < 0 || side > 1 || Math.abs(plane * size - line - side) > 0.001f) return null;
        int[] runs = walls[(horizontal ? 2 * width : 0) + side * size + line];
        if (runs == null || runs.length <= 2) return null;
        // 只裁切原版生成器合并的整条侧壁，不改自定义模型已裁好的短边。
        float start = horizontal ? RemixCapturingConsumer.cardX(runs[0], width)
                : RemixCapturingConsumer.cardY(runs[0], height);
        float end = horizontal ? RemixCapturingConsumer.cardX(runs[runs.length - 1], width)
                : RemixCapturingConsumer.cardY(runs[runs.length - 1], height);
        for (int offset = 0; offset < 32; offset += 8) {
            float pos = Float.intBitsToFloat(vd[offset + 1 - axis]);
            if (pos != start && pos != end) return null;
        }
        return runs;
    }
}
