/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;

/** 统一管理常驻场景的实例句柄。 */
public class RemixInstanceStore extends RemixAssetStore<RemixInstance> {

    private static RemixInstanceStore INSTANCE;

    private RemixInstanceStore(RemixAPI api) { super(api); }

    public static void init(RemixAPI api) { INSTANCE = new RemixInstanceStore(api); }

    public static RemixInstanceStore get() { return INSTANCE; }

    public static void shutdown() {
        if (INSTANCE == null) return;
        INSTANCE.destroyAll();
        INSTANCE = null;
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        if (handle != RemixInstance.INACTIVE_HANDLE) {
            api.sceneInstanceRemove(handle);
        }
    }
}
