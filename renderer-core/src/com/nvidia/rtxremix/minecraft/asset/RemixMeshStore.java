/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;

/** 集中管理网格句柄。工作线程准备几何，由渲染线程创建原生网格。 */
public class RemixMeshStore extends RemixAssetStore<RemixMesh> {

    private static RemixMeshStore INSTANCE;

    private RemixMeshStore(RemixAPI api) { super(api); }

    public static void init(RemixAPI api) { INSTANCE = new RemixMeshStore(api); }

    public static RemixMeshStore get() { return INSTANCE; }

    public static void shutdown() {
        if (INSTANCE == null) return;
        INSTANCE.destroyAll();
        INSTANCE = null;
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyMesh(handle);
    }
}
