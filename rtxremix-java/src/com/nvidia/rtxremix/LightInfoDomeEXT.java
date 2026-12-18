/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 穹顶光源扩展。使用环境贴图从各个方向照亮场景，实现基于图像的照明。
 */
public class LightInfoDomeEXT {
    public float[] transform = new float[12];
    public long colorTexture;
    public float opacity = 1.0f;
    public int blendType = MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA;

    public LightInfoDomeEXT() {
        // 默认交换 Y 和 Z 轴，将 Y 轴朝上的等距柱状投影转换到 Remix 坐标系。
        //   [1, 0, 0, 0]
        //   [0, 0, 1, 0]
        //   [0, 1, 0, 0]
        transform[0]  = 1; transform[1]  = 0; transform[2]  = 0; transform[3]  = 0;
        transform[4]  = 0; transform[5]  = 0; transform[6]  = 1; transform[7]  = 0;
        transform[8]  = 0; transform[9]  = 1; transform[10] = 0; transform[11] = 0;
    }

    public void setColorTexture(long textureHandle) {
        this.colorTexture = textureHandle;
    }

    public void setOpacity(float opacity) {
        this.opacity = opacity;
    }

    public void setBlendType(int blendType) {
        this.blendType = blendType;
    }
}
