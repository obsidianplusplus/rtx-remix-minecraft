/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

/** 引用队列检测到泄漏后仅发布轻量记录，由资源库在渲染线程回收实际句柄。 */
public final class LeakRecord {
    private final long hash;
    private final long handle;

    public LeakRecord(long hash, long handle) {
        this.hash = hash;
        this.handle = handle;
    }

    public long hash() {
        return hash;
    }

    public long handle() {
        return handle;
    }
}
