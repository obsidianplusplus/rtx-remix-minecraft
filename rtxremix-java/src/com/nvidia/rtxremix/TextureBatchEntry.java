/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 将发往同一纹理句柄的一项或多项{@link TexturePatch 补丁}编成一组。
 * 运行时先应用组内全部补丁，再限定在所有补丁矩形的并集内重新生成多级渐远纹理。
 */
public final class TextureBatchEntry {
    public long handle;
    public TexturePatch[] patches;
}
