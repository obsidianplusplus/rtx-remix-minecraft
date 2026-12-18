/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 相机类型标识。
 */
public final class CameraType {
    public static final int WORLD = 0;
    public static final int SKY = 1;
    public static final int VIEW_MODEL = 2;

    private CameraType() {}
}
