/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.terrain.LightStorageSnapshotAccess;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import com.nvidia.rtxremix.minecraft.mixin.ChunkLightProviderAccessor;

/** 在渲染线程管理客户端光照引擎发布的快照。 */
public final class ClientLightSnapshots {
    private ClientLightSnapshots() {
    }

    /** 将方块光与天光存储中共享的实时映射改为独立副本，确保工作线程可以安全读取。 */
    public static void publishRealSnapshots(ClientLevel world) {
        LevelLightEngine provider = world.getLightEngine();
        for (LightLayer type : LightLayer.values()) {
            if (provider.getLayerListener(type) instanceof ChunkLightProviderAccessor access
                    && access.rtxremix$getLightStorage() instanceof LightStorageSnapshotAccess storage) {
                storage.rtxremix$publishRealSnapshot();
            }
        }
    }
}
