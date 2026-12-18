/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;

/**
 * GPU 实例化扩展。逐实例变换以紧凑的 float[12] 数组存放在直接 ByteBuffer 中，每个变换占 48 字节。
 */
public class InstanceInfoGpuInstancingEXT {
    public ByteBuffer transformData;
    public int count;

    public InstanceInfoGpuInstancingEXT() {}
}
