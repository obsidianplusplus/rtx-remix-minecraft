/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;

/** 集中管理材质句柄，释放时必须遵循网格、材质、纹理的依赖顺序。 */
public class RemixMaterialStore extends RemixAssetStore<RemixMaterial> {

    private static RemixMaterialStore INSTANCE;

    private RemixMaterialStore(RemixAPI api) { super(api); }

    public static void init(RemixAPI api) { INSTANCE = new RemixMaterialStore(api); }

    public static RemixMaterialStore get() { return INSTANCE; }

    public void update(RemixMaterial material, MaterialInfo newInfo) {
        material.update(api, newInfo);
    }

    public static void shutdown() {
        if (INSTANCE == null) return;
        INSTANCE.destroyAll();
        INSTANCE = null;
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyMaterial(handle);
    }
}
