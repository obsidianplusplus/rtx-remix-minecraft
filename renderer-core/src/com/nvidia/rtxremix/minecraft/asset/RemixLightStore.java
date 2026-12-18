/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.RemixAPI;

/** 集中管理光源句柄，创建与销毁均在渲染线程执行。 */
public class RemixLightStore extends RemixAssetStore<RemixLight> {

    private static RemixLightStore INSTANCE;

    private RemixLightStore(RemixAPI api) { super(api); }

    public static void init(RemixAPI api) { INSTANCE = new RemixLightStore(api); }

    public static RemixLightStore get() { return INSTANCE; }

    /** 保留哈希标识并原地更新现有光源属性。 */
    public void update(RemixLight light, LightInfo newInfo) {
        light.update(api, newInfo);
    }

    public static void shutdown() {
        if (INSTANCE == null) return;
        INSTANCE.destroyAll();
        INSTANCE = null;
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyLight(handle);
    }
}
