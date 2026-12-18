/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiConsumer;

/** 网格、材质、纹理、光源及实例的资源基类，通过读写锁维护句柄、状态和泄漏跟踪。 */
public abstract class RemixAssetBase {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixAssetBase.class);
    private static final ReferenceQueue<RemixAssetBase> LEAK_QUEUE = new ReferenceQueue<>();
    private static final Set<LeakCleanup> LEAK_CLEANUPS =
            Collections.newSetFromMap(new ConcurrentHashMap<LeakCleanup, Boolean>());

    static {
        Thread reaper = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        ((LeakCleanup) LEAK_QUEUE.remove()).clean(true);
                    } catch (InterruptedException ignored) {
                        // 泄漏监视线程与进程同寿命。
                    }
                }
            }
        }, "RTX Remix asset leak reaper");
        reaper.setDaemon(true);
        reaper.start();
    }

    protected final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();

    protected long handle;
    protected long hash;
    protected DeletionReason deletionFlag = DeletionReason.NOT_DELETED;
    protected boolean dataDisposed;
    protected RemixAPI api;

    private final AtomicInteger cleanerDeletionOrdinal = new AtomicInteger(DeletionReason.NOT_DELETED.ordinal());
    private final AtomicLong cleanerHandleRef = new AtomicLong();
    private LeakCleanup cleanable;
    private BiConsumer<Long, RemixAssetBase> deletionReporter;

    /** 资源库确定哈希标识后，将此资源的泄漏监视器登记到共享引用队列。 */
    void registerCleaner(BiConsumer<Long, Long> leakReporter,
                         BiConsumer<Long, RemixAssetBase> deletionReporter) {
        rwLock.writeLock().lock();
        try {
            long capturedHash = this.hash;
            AtomicInteger delOrd = this.cleanerDeletionOrdinal;
            AtomicLong hRef = this.cleanerHandleRef;
            this.deletionReporter = deletionReporter;

            this.cleanable = new LeakCleanup(
                    this, capturedHash, delOrd, hRef, leakReporter);
            LEAK_CLEANUPS.add(this.cleanable);
            if (this.deletionFlag != DeletionReason.NOT_DELETED) {
                this.cleanable.clean(false);
                this.cleanable = null;
                reportDeletion();
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** 资源库取得哈希标识后才可使用指定 API 创建资源。 */
    void create(RemixAPI api, long hash, boolean disposeData) {
        rwLock.writeLock().lock();
        try {
            if (this.handle != 0) {
                throw new IllegalStateException(typeName() + " already created (hash=0x"
                        + Long.toHexString(this.hash) + ")");
            }
            this.api = api;
            this.hash = hash;
            this.handle = doCreate(api, hash);
            cleanerHandleRef.set(this.handle);
            if (disposeData) {
                doDisposeData();
                dataDisposed = true;
            }
        } catch (RuntimeException e) {
            this.handle = 0;
            cleanerHandleRef.set(0);
            if (disposeData && !dataDisposed) {
                try {
                    doDisposeData();
                    dataDisposed = true;
                } catch (RuntimeException cleanupError) {
                    e.addSuppressed(cleanupError);
                    LOGGER.warn("Failed to dispose {} creation data after create failure",
                            typeName(), cleanupError);
                }
            }
            throw e;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public void destroy() {
        destroy(DeletionReason.DIRECT_REQUEST);
    }

    public void destroy(DeletionReason reason) {
        rwLock.writeLock().lock();
        try {
            if (deletionFlag != DeletionReason.NOT_DELETED) {
                LOGGER.warn("Thread '{}' tried to destroy already-deleted {}(hash=0x{}, reason={})",
                        Thread.currentThread().getName(), typeName(),
                        Long.toHexString(hash), deletionFlag);
                return;
            }

            // 原生销毁失败时必须保持资源存活，避免资源库回收仍持有有效句柄的最后一个 Java 对象。
            if (handle != 0 && api != null) {
                doDestroy(api, handle);
            }
            handle = 0;
            cleanerHandleRef.set(0);

            deletionFlag = reason;
            cleanerDeletionOrdinal.set(reason.ordinal());
            LeakCleanup registeredCleaner = cleanable;
            cleanable = null;
            if (registeredCleaner != null) {
                registeredCleaner.clean(false);
            }
            reportDeletion();

            if (!dataDisposed) {
                doDisposeData();
                dataDisposed = true;
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void reportDeletion() {
        BiConsumer<Long, RemixAssetBase> reporter = deletionReporter;
        deletionReporter = null;
        if (reporter != null) {
            reporter.accept(hash, this);
        }
    }

    private static final class LeakCleanup extends PhantomReference<RemixAssetBase> {
        private final long hash;
        private final AtomicInteger deletionOrdinal;
        private final AtomicLong handle;
        private final BiConsumer<Long, Long> reporter;

        LeakCleanup(RemixAssetBase referent, long hash,
                    AtomicInteger deletionOrdinal, AtomicLong handle,
                    BiConsumer<Long, Long> reporter) {
            super(referent, LEAK_QUEUE);
            this.hash = hash;
            this.deletionOrdinal = deletionOrdinal;
            this.handle = handle;
            this.reporter = reporter;
        }

        void clean(boolean collected) {
            if (!LEAK_CLEANUPS.remove(this)) return;
            clear();
            if (!collected
                    || deletionOrdinal.get() != DeletionReason.NOT_DELETED.ordinal()) {
                return;
            }
            long leaked = handle.get();
            LOGGER.error("MEMORY LEAK: {}(hash=0x{}) was GC'd without destroy()!",
                    leaked != 0 ? "Asset" : "UninitialisedAsset",
                    Long.toHexString(hash));
            if (reporter != null && leaked != 0) {
                reporter.accept(hash, leaked);
            }
        }
    }

    // 加读锁的查询方法。

    public boolean isDeleted() {
        rwLock.readLock().lock();
        try {
            return deletionFlag != DeletionReason.NOT_DELETED;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /** 仅限同一渲染线程使用的无锁删除状态查询。 */
    public boolean isDeletedFast() {
        return deletionFlag != DeletionReason.NOT_DELETED;
    }

    public boolean isAlive() {
        rwLock.readLock().lock();
        try {
            return handle != 0 && deletionFlag == DeletionReason.NOT_DELETED;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public long getHandle() {
        rwLock.readLock().lock();
        try {
            return handle;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /** 无锁读取句柄。创建、替换和销毁必须全部由同一渲染线程串行执行。 */
    public long getHandleFast() {
        return handle;
    }

    public long getHash() {
        return hash;
    }

    public DeletionReason getDeletionFlag() {
        rwLock.readLock().lock();
        try {
            return deletionFlag;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    // 由资源子类实现的操作。

    protected abstract long doCreate(RemixAPI api, long hash);

    protected abstract void doDestroy(RemixAPI api, long handle);

    /** 在写锁保护下释放创建资源时用到的原生缓冲区。 */
    protected abstract void doDisposeData();

    /** 原地重建或更新后在写锁保护下替换原生句柄。 */
    protected final void replaceNativeHandle(long newHandle) {
        handle = newHandle;
        cleanerHandleRef.set(newHandle);
    }

    /** 返回日志中显示的资源类型名。 */
    protected abstract String typeName();
}
