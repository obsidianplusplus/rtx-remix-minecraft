/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 为蒙皮网格动画提供逐实例骨骼变换。
 *
 * <p>保存变换数量和一个直接 ByteBuffer。每个变换以紧凑的 float[12] 格式占用 48 字节，缓冲区直接交给 C 桥接层。</p>
 */
public class InstanceInfoBoneTransformsEXT {

    public static final int MAX_BONES = 256;
    private static final int FLOATS_PER_BONE = 12;
    private static final int BYTES_PER_BONE = FLOATS_PER_BONE * 4;

    public ByteBuffer transformData;
    public int count;

    public InstanceInfoBoneTransformsEXT() {}

    /**
     * 将 {@link Transform} 数组打包到内部直接 ByteBuffer，供 C 桥接层使用。
     */
    public void setBoneTransforms(Transform[] transforms) {
        count = transforms.length;
        if (transformData == null || transformData.capacity() < count * BYTES_PER_BONE) {
            transformData = ByteBuffer.allocateDirect(count * BYTES_PER_BONE)
                    .order(ByteOrder.LITTLE_ENDIAN);
        }
        transformData.clear();
        for (int i = 0; i < count; i++) {
            float[] m = transforms[i].matrix;
            for (int j = 0; j < FLOATS_PER_BONE; j++) {
                transformData.putFloat(m[j]);
            }
        }
        transformData.flip();
    }
}
