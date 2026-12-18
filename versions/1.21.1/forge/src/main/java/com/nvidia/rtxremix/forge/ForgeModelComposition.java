/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

/**
 * Forge 为组合模型本身注入了扩展方法，因此要检查各个子模型，
 * 才能判断这次绘制是否需要使用扩展接口。
 */
public interface ForgeModelComposition {
    boolean rtxremix$hasCustomChildren();
}
