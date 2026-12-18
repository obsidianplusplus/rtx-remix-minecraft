/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;

/** 集中管理纹理句柄，纹理的创建和销毁都在渲染线程执行。 */
public class RemixTextureStore extends RemixAssetStore<RemixTexture> {

    private static RemixTextureStore INSTANCE;

    private RemixTextureStore(RemixAPI api) { super(api); }

    public static void init(RemixAPI api) { INSTANCE = new RemixTextureStore(api); }

    public static RemixTextureStore get() { return INSTANCE; }

    public static void shutdown() {
        if (INSTANCE == null) return;
        INSTANCE.destroyAll();
        INSTANCE = null;
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyTexture(handle);
    }
}
