/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.RemixAPI;
import org.slf4j.LoggerFactory;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** 封装球形、矩形、平行光等 Remix 光源资源。 */
public class RemixLight extends RemixAssetBase {

    private LightInfo lightInfo;
    private final List<ByteBuffer> nativeBuffers = new ArrayList<>();

    public RemixLight(LightInfo lightInfo, List<ByteBuffer> nativeBuffers) {
        this.lightInfo = lightInfo;
        if (nativeBuffers != null) this.nativeBuffers.addAll(nativeBuffers);
    }

    /** 把光源加入当前帧绘制列表，后续帧仍需重新提交。 */
    public void draw(RemixAPI api) {
        rwLock.readLock().lock();
        try {
            if (handle != 0 && deletionFlag == DeletionReason.NOT_DELETED)
                api.drawLightInstance(handle);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /** 仅限渲染线程调用的无锁绘制方法。 */
    public void drawFast(RemixAPI api) {
        if (handle != 0 && deletionFlag == DeletionReason.NOT_DELETED)
            api.drawLightInstance(handle);
    }

    /** 更新光源属性时保持哈希标识不变，让运行时识别为同一光源。 */
    void update(RemixAPI api, LightInfo newInfo) {
        rwLock.writeLock().lock();
        try {
            if (handle == 0 || deletionFlag != DeletionReason.NOT_DELETED)
                throw new IllegalStateException("Cannot update a light that is not alive");
            newInfo.hash = this.hash;
            long oldHandle = handle;
            long newHandle = api.createLight(newInfo);
            if (oldHandle != 0 && oldHandle != newHandle) {
                try {
                    api.destroyLight(oldHandle);
                } catch (RuntimeException e) {
                    // 运行时可能已经在内部替换了相同哈希的光源，切勿重复释放新句柄。
                    LoggerFactory.getLogger(RemixLight.class)
                            .warn("Failed to destroy replaced light handle 0x{} for hash 0x{}: {}",
                                    Long.toHexString(oldHandle), Long.toHexString(hash), e.getMessage());
                }
            }
            replaceNativeHandle(newHandle);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    protected long doCreate(RemixAPI api, long hash) {
        lightInfo.hash = hash;
        long result = api.createLight(lightInfo);
        Reference.reachabilityFence(nativeBuffers);
        Reference.reachabilityFence(lightInfo);
        return result;
    }

    @Override
    protected void doDestroy(RemixAPI api, long handle) {
        api.destroyLight(handle);
    }

    @Override
    protected void doDisposeData() {
        nativeBuffers.clear();
        lightInfo = null;
    }

    @Override
    protected String typeName() {
        return "RemixLight";
    }
}
