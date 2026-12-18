/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;

/** 各类 Remix 资源共用的单例存储，分配不冲突的随机 64 位标识并追踪资源的生命周期。 */
public abstract class RemixAssetStore<T extends RemixAssetBase> {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixAssetStore.class);
    private static final int MAX_HASH_RETRIES = 64;

    protected final ConcurrentHashMap<Long, T> assets = new ConcurrentHashMap<>();
    protected final ConcurrentLinkedQueue<LeakRecord> livingDeadAssets = new ConcurrentLinkedQueue<>();
    protected final RemixAPI api;

    protected RemixAssetStore(RemixAPI api) {
        this.api = api;
    }

    /** 创建资源的统一入口。先申请无冲突的标识，成功创建后登记到资源库。 */
    public T create(T asset, boolean disposeData) {
        long hash = nextHash();

        int retries = 0;
        while (assets.putIfAbsent(hash, asset) != null) {
            retries++;
            if (retries > MAX_HASH_RETRIES) {
                throw new IllegalStateException("Hash collision limit exceeded after "
                        + MAX_HASH_RETRIES + " random retries");
            }
            hash = nextHash();
        }

        try {
            asset.create(api, hash, disposeData);
            asset.registerCleaner(this::reportLeak, this::reportDeletion);
        } catch (RuntimeException e) {
            assets.remove(hash);
            throw e;
        }
        return asset;
    }

    /** 默认在创建后释放临时数据的便捷重载。 */
    public T create(T asset) {
        return create(asset, true);
    }

    private static long nextHash() {
        long h = ThreadLocalRandom.current().nextLong();
        return h != 0 ? h : 1;
    }

    /** 从队列回收泄漏的句柄，无需完整遍历资源表。 */
    public void drainLeaks() {
        LeakRecord leak;
        while ((leak = livingDeadAssets.poll()) != null) {
            if (leak.handle() != 0) {
                try {
                    destroyLeakedHandle(api, leak.handle());
                } catch (RemixException e) {
                    LOGGER.warn("Failed to destroy leaked handle (hash=0x{}): {}",
                            Long.toHexString(leak.hash()), e.getMessage());
                }
            }
            assets.remove(leak.hash());
        }
    }

    /** 处理生命周期清理队列，移除已显式销毁的资源并回收泄漏句柄。 */
    public void gc() {
        drainLeaks();
    }

    /** 销毁所有仍存活的资源，处理泄漏队列并清空映射。 */
    public void destroyAll() {
        Object[] snapshot = assets.values().toArray();
        for (Object value : snapshot) {
            @SuppressWarnings("unchecked")
            T asset = (T) value;
            if (!asset.isDeleted()) {
                try {
                    asset.destroy(DeletionReason.DIRECT_REQUEST);
                } catch (RuntimeException e) {
                    LOGGER.warn("Error destroying asset during shutdown: {}", e.getMessage());
                }
            }
        }
        gc();
        assets.clear();
    }

    public int size() {
        return assets.size();
    }

    void reportLeak(Long hash, Long handle) {
        livingDeadAssets.add(new LeakRecord(hash, handle));
    }

    private void reportDeletion(Long hash, RemixAssetBase asset) {
        assets.remove(hash, asset);
    }

    /** 子类根据资源类型调用对应的原生销毁操作。 */
    protected abstract void destroyLeakedHandle(RemixAPI api, long handle);
}
