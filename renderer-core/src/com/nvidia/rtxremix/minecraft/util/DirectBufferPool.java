/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.Buffer;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** 按容量分组的线程安全直接缓冲池。对外借出的缓冲区必须经最后一个所有者归还。 */
public final class DirectBufferPool {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectBufferPool.class);

    private static final int MIN_ORDER = 12;  // 4 KB
    private static final int MAX_ORDER = 26;  // 64 MB
    private static final int BIN_COUNT = MAX_ORDER - MIN_ORDER + 1;

    private static final int PREWARM_PER_BIN = 4;
    private static final long DEFAULT_MAX_POOLED_BYTES = 256L * 1024L * 1024L;
    private static final long MAX_POOLED_BYTES = Math.max(0L,
            Long.getLong("rtxremix.directBufferPool.maxBytes", DEFAULT_MAX_POOLED_BYTES));

    private static final Boolean IN_FLIGHT = Boolean.TRUE;
    private static final Boolean IDLE = Boolean.FALSE;

    @SuppressWarnings("unchecked")
    private static final ConcurrentLinkedQueue<ByteBuffer>[] BINS = new ConcurrentLinkedQueue[BIN_COUNT];
    private static final AtomicLong pooledBytes = new AtomicLong();
    /** 当前分配总量，包含借出及池内闲置的字节数。 */
    private static final AtomicLong allocatedBytes = new AtomicLong();
    /** 按缓冲区身份跟踪所有活动分配的所有权，避免重复归还。 */
    private static final ConcurrentHashMap<IdentityKey, Boolean> owned = new ConcurrentHashMap<>();
    private static final AtomicBoolean prewarmed = new AtomicBoolean();
    private static final Allocator JVM_ALLOCATOR = new Allocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return ByteBuffer.allocateDirect(bytes);
        }

        @Override
        public void free(ByteBuffer buffer) {
            // 兼容分配器创建的缓冲区由 JVM 管理，不可交给本地释放函数。
        }
    };
    private static volatile Allocator allocator = detectAllocator();

    static {
        for (int i = 0; i < BIN_COUNT; i++) {
            BINS[i] = new ConcurrentLinkedQueue<>();
        }
    }

    public interface Allocator {
        ByteBuffer allocate(int bytes);

        void free(ByteBuffer buffer);
    }

    /** 首次分配之前安装进程级分配器，各加载器共用一套内存管理方式。 */
    public static void setAllocator(Allocator value) {
        if (value == null) throw new NullPointerException("value");
        if (allocatedBytes.get() != 0) {
            throw new IllegalStateException("Direct buffer allocator changed after first use");
        }
        allocator = value;
    }

    private static Allocator detectAllocator() {
        try {
            Class<?> memoryUtil = Class.forName("org.lwjgl.system.MemoryUtil");
            final Method allocate = memoryUtil.getMethod("memAlloc", int.class);
            final Method free = memoryUtil.getMethod("memFree", Buffer.class);
            return new Allocator() {
                @Override
                public ByteBuffer allocate(int bytes) {
                    try {
                        return (ByteBuffer) allocate.invoke(null, bytes);
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException("LWJGL native buffer allocation failed", failure);
                    }
                }

                @Override
                public void free(ByteBuffer buffer) {
                    try {
                        free.invoke(null, buffer);
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException("LWJGL native buffer release failed", failure);
                    }
                }
            };
        } catch (ReflectiveOperationException unavailable) {
            LOGGER.warn("LWJGL native allocator unavailable; direct buffers will use JVM-managed cleanup: {}",
                    unavailable.toString());
            return JVM_ALLOCATOR;
        }
    }

    private static void ensurePrewarmed() {
        if (!prewarmed.compareAndSet(false, true)) return;
        for (int order = 18; order <= 23; order++) {
            ConcurrentLinkedQueue<ByteBuffer> bin = BINS[order - MIN_ORDER];
            for (int j = 0; j < PREWARM_PER_BIN; j++) {
                long after = pooledBytes.addAndGet(1L << order);
                if (after <= MAX_POOLED_BYTES) {
                    ByteBuffer buf = allocate(1 << order);
                    owned.put(new IdentityKey(buf), IDLE);
                    bin.offer(buf);
                } else {
                    pooledBytes.addAndGet(-(1L << order));
                }
            }
        }
    }

    private DirectBufferPool() {}

    /** 取出容量不小于指定字节数的直接缓冲区。 */
    public static ByteBuffer acquire(int minBytes) {
        ensurePrewarmed();
        int order = orderFor(minBytes);
        if (order > MAX_ORDER) {
            return allocate(minBytes);
        }
        ConcurrentLinkedQueue<ByteBuffer> bin = BINS[order - MIN_ORDER];
        ByteBuffer buf = bin.poll();
        if (buf != null) {
            pooledBytes.addAndGet(-buf.capacity());
            owned.put(new IdentityKey(buf), IN_FLIGHT);
            buf.clear();
            return buf;
        }
        return allocate(1 << order);
    }

    /** 归还可复用缓冲区，超出保留容量时释放，忽略已闲置的重复归还。 */
    public static void release(ByteBuffer buf) {
        if (buf == null || !buf.isDirect()) {
            return;
        }
        IdentityKey key = new IdentityKey(buf);
        if (!owned.replace(key, IN_FLIGHT, IDLE)) {
            if (owned.containsKey(key)) {
                LOGGER.warn("Direct buffer released twice ({} bytes); the second owner's reference is stale",
                        buf.capacity(), new IllegalStateException("second release"));
            }
            return;
        }
        long bytes = buf.capacity();
        int order = orderFor(buf.capacity());
        if (order <= MAX_ORDER && bytes == (1L << order)) {
            long after = pooledBytes.addAndGet(bytes);
            if (after <= MAX_POOLED_BYTES) {
                buf.clear();
                BINS[order - MIN_ORDER].offer(buf);
                return;
            }
            pooledBytes.addAndGet(-bytes);
        }
        free(buf);
    }

    /** 当前在用及空闲的已分配字节总数。 */
    public static long allocatedBytes() {
        return allocatedBytes.get();
    }

    /** 查询空闲分组内的字节总数，供诊断使用。 */
    public static long pooledBytes() {
        return pooledBytes.get();
    }

    private static ByteBuffer allocate(int bytes) {
        ByteBuffer buf = allocator.allocate(bytes);
        owned.put(new IdentityKey(buf), IN_FLIGHT);
        allocatedBytes.addAndGet(bytes);
        return buf.order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void free(ByteBuffer buf) {
        if (owned.remove(new IdentityKey(buf)) != null) {
            allocatedBytes.addAndGet(-buf.capacity());
            allocator.free(buf);
        }
    }

    private static final class IdentityKey {
        private final ByteBuffer buffer;
        private final int hash;

        IdentityKey(ByteBuffer buffer) {
            this.buffer = buffer;
            this.hash = System.identityHashCode(buffer);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof IdentityKey
                    && ((IdentityKey) other).buffer == buffer;
        }
    }

    private static int orderFor(int bytes) {
        if (bytes <= (1 << MIN_ORDER)) return MIN_ORDER;
        return 32 - Integer.numberOfLeadingZeros(bytes - 1);
    }
}
