/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * {@code remixapi_UpdateTextureFromMemory} 的多句柄批量描述。
 * 一次提供多项 {@link TextureBatchEntry} 即可更新任意数量的纹理，分摊跨 API 调用的开销。
 */
public final class TexturePatchInfo {
    public TextureBatchEntry[] entries;
}
