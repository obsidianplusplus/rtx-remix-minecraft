/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.asset.RemixMesh;

/**
 * 按帧统计渲染线程上地形管线调用原生 Remix API 的次数。
 *
 * <p>安装和回收各有时间预算。要判断帧耗时突增是否源自地形，还需知道创建的网格页数、携带的字节数以及增删的场景对象数。
 * 此类只记录这些数量，不读取时钟。耗时由加载器的性能分析适配器记录，某些基准测试设备上逐次原生调用计时本身就会产生开销。
 */
public final class TerrainNativeCallStats {

    private int pagesInstalled;
    private long installBytes;
    private int instancesAdded;
    private int instancesRemoved;
    private int meshesDestroyed;

    /** 新帧开始时清空统计。 */
    public void beginFrame() {
        pagesInstalled = 0;
        installBytes = 0;
        instancesAdded = 0;
        instancesRemoved = 0;
        meshesDestroyed = 0;
    }

    /** 记录一次原生网格页创建。 */
    public void pageCreated(RemixMesh mesh) {
        pagesInstalled++;
        installBytes += mesh.estimatedNativeBytes();
    }

    /** 记录一次为新页添加保留场景实例的操作。 */
    public void instanceAdded() {
        instancesAdded++;
    }

    /** 记录一次回收时移除保留场景实例的操作。 */
    public void instanceRemoved() {
        instancesRemoved++;
    }

    /** 记录一次回收时销毁网格的操作。 */
    public void meshDestroyed() {
        meshesDestroyed++;
    }

    /** 本帧创建的原生网格页数。 */
    public int pagesInstalled() {
        return pagesInstalled;
    }

    /** 本帧创建的各页所占原生内存估算字节数。 */
    public long installBytes() {
        return installBytes;
    }

    public int instancesAdded() {
        return instancesAdded;
    }

    public int instancesRemoved() {
        return instancesRemoved;
    }

    public int meshesDestroyed() {
        return meshesDestroyed;
    }
}
