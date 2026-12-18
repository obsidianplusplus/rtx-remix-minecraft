/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

/** 单个实体图层中顶点及刚性部件的零拷贝视图。面数组和精灵仅作为对象身份键，核心不依赖其具体游戏类型。 */
public interface CapturedEntityGeometry {
    // 64 像素的植物纹理在裁出叶片侧壁后可能需要五千多个顶点。
    int MAX_VERTICES = 8192;

    int getPartCount();
    int getPartStart(int part);
    int getPartVertexCount(int part);
    int getPartBone(int part);
    long getPartHash(int part);
    Object getPartSides(int part);
    Object getPartSprite(int part);
    int getPartTint(int part);
    int getPartBlockItemLayer(int part);
    boolean isPartDoused(int part);
    int cardFaceOfPartStartingAt(int start);

    int getVertexCount();
    float[] getPx();
    float[] getPy();
    float[] getPz();
    float[] getNx();
    float[] getNy();
    float[] getNz();
    float[] getTu();
    float[] getTv();
    int[] getColors();
    int[] getTexcoordBoundsMin();
    int[] getTexcoordBoundsMax();

    void clear();
    void finishOpenVertex();
    void emitCuboid(Object sides, int color, int boneIndex, Object sprite);
    void emitCuboid(
            Object sides,
            int color,
            int boneIndex,
            Object sprite,
            float shellOffset);
}
