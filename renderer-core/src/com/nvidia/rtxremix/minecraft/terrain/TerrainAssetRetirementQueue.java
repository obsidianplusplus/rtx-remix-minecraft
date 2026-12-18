/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.minecraft.asset.RemixInstance;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;

/**
 * 渲染线程按预算回收地形实例与网格的队列。
 *
 * <p>先移除实例，网格至少保留到再跨过一个场景帧边界后才能释放。这样既能限制原生场景每帧的处理量，也不会提前释放上一提交帧可能仍在引用的几何体。
 */
public final class TerrainAssetRetirementQueue {

    private static final long MIB = 1024L * 1024L;
    private static final long RETIRE_TIME_BUDGET_NS = Math.max(250_000L,
            Long.getLong("rtxremix.chunk.meshRetireBudgetNs", 750_000L));
    // 计数阈值按高速飞行时的突发卸载量设置，
    // 真正限制内存的是字节阈值。
    private static final int RETIRE_SOFT_COUNT = Math.max(4,
            Integer.getInteger("rtxremix.chunk.meshRetireSoftCount", 256));
    private static final int RETIRE_HARD_COUNT = Math.max(RETIRE_SOFT_COUNT,
            Integer.getInteger("rtxremix.chunk.meshRetireHardCount", 512));
    private static final long RETIRE_SOFT_BYTES = Math.max(64L * MIB,
            Long.getLong("rtxremix.chunk.meshRetireSoftBytes", 256L * MIB));
    private static final long RETIRE_HARD_BYTES = Math.max(RETIRE_SOFT_BYTES,
            Long.getLong("rtxremix.chunk.meshRetireHardBytes", 512L * MIB));

    private static final class RetiredInstance {
        private final RemixInstance instance;
        private final RemixMesh mesh;
        private final long estimatedBytes;

        RetiredInstance(RemixInstance instance, RemixMesh mesh, long estimatedBytes) {
            this.instance = instance;
            this.mesh = mesh;
            this.estimatedBytes = estimatedBytes;
        }

        RemixInstance instance() { return instance; }
        RemixMesh mesh() { return mesh; }
        long estimatedBytes() { return estimatedBytes; }
    }

    private static final class RetiredMesh {
        private final RemixMesh mesh;
        private final long eligibleFrame;
        private final long estimatedBytes;

        RetiredMesh(RemixMesh mesh, long eligibleFrame, long estimatedBytes) {
            this.mesh = mesh;
            this.eligibleFrame = eligibleFrame;
            this.estimatedBytes = estimatedBytes;
        }

        RemixMesh mesh() { return mesh; }
        long eligibleFrame() { return eligibleFrame; }
        long estimatedBytes() { return estimatedBytes; }
    }

    private final ArrayDeque<RetiredInstance> retiredInstances = new ArrayDeque<>();
    private final ArrayDeque<RetiredMesh> retiredMeshes = new ArrayDeque<>();
    private final LongSupplier nanoTime;
    private final TerrainNativeCallStats nativeCalls;
    private long retirementFrame;
    private long retiredMeshBytes;
    private boolean retirementBackpressured;
    private boolean lastDrainBudgetHit;

    public TerrainAssetRetirementQueue(TerrainNativeCallStats nativeCalls) {
        this(System::nanoTime, nativeCalls);
    }

    TerrainAssetRetirementQueue(LongSupplier nanoTime, TerrainNativeCallStats nativeCalls) {
        this.nanoTime = nanoTime;
        this.nativeCalls = nativeCalls;
    }

    /** 将不再被引用的实例和网格排队，按预算回收原生资源。 */
    public void retire(RemixInstance instance) {
        if (instance == null) return;

        RemixMesh mesh = instance.getMesh();
        if (instance.isDeleted()) {
            retire(mesh);
            return;
        }

        long estimatedBytes = mesh != null && !mesh.isDeleted()
                ? mesh.estimatedNativeBytes()
                : 0;
        retiredInstances.addLast(new RetiredInstance(instance, mesh, estimatedBytes));
        retiredMeshBytes += estimatedBytes;
    }

    /** 将不再被引用的网格排队，按预算回收原生资源。 */
    public void retire(RemixMesh mesh) {
        if (mesh == null || mesh.isDeleted()) return;

        long estimatedBytes = mesh.estimatedNativeBytes();
        retiredMeshes.addLast(new RetiredMesh(
                mesh, retirementFrame + 1, estimatedBytes));
        retiredMeshBytes += estimatedBytes;
    }

    /** 执行本帧允许的原生操作并推进场景帧计数。 */
    public void drainFrame() {
        drain(false, Long.MAX_VALUE);
        retirementFrame++;
    }

    /**
     * 超过调用方共享的地形截止时间后停止发起新的原生操作。仍允许执行一个原子操作，避免其他地形工作长期挤占回收机会。
     */
    public void drainFrame(long sharedDeadline) {
        drain(false, sharedDeadline);
        retirementFrame++;
    }

    /** 同步销毁全部排队资源并重置队列状态。 */
    public void clear() {
        drain(true, Long.MAX_VALUE);
        retirementFrame = 0;
        retiredMeshBytes = 0;
        retirementBackpressured = false;
    }

    public int pendingRetirements() {
        return retiredInstances.size() + retiredMeshes.size();
    }

    public long pendingRetirementBytes() {
        return retiredMeshBytes;
    }

    public boolean lastDrainBudgetHit() {
        return lastDrainBudgetHit;
    }

    /**
     * 新地形安装仅按字节数限流。条目数量不会暂停呈现，只有实际的原生内存压力才会触发暂停。
     */
    public boolean retirementBytesBackpressured() {
        return retiredMeshBytes >= RETIRE_HARD_BYTES;
    }

    /** 采用滞回阈值控制生产者暂停，等待原生资源回收赶上进度。 */
    public boolean retirementBackpressured() {
        int pendingRetirements = pendingRetirements();
        if (!retirementBackpressured) {
            retirementBackpressured = pendingRetirements >= RETIRE_SOFT_COUNT
                    || retiredMeshBytes >= RETIRE_SOFT_BYTES;
        } else if (pendingRetirements <= RETIRE_SOFT_COUNT / 2
                && retiredMeshBytes <= RETIRE_SOFT_BYTES / 2) {
            retirementBackpressured = false;
        }
        return retirementBackpressured;
    }

    private void drain(boolean destroyAll, long sharedDeadline) {
        lastDrainBudgetHit = false;
        long deadline = Math.min(
                nanoTime.getAsLong() + RETIRE_TIME_BUDGET_NS, sharedDeadline);
        boolean pressure = pendingRetirements() >= RETIRE_HARD_COUNT
                || retiredMeshBytes >= RETIRE_HARD_BYTES;
        long pressureByteQuota = pressure
                ? Math.max(MIB, (retiredMeshBytes - (RETIRE_SOFT_BYTES / 2) + 59) / 60)
                : 0;
        int destroyed = 0;
        long destroyedBytes = 0;
        boolean preferInstance = true;

        while (true) {
            RetiredInstance retiredInstance = retiredInstances.peekFirst();
            RetiredMesh retiredMesh = retiredMeshes.peekFirst();
            boolean meshEligible = retiredMesh != null
                    && (destroyAll || retiredMesh.eligibleFrame() <= retirementFrame);
            if (retiredInstance == null && !meshEligible) return;

            if (!destroyAll && destroyed > 0) {
                if (nanoTime.getAsLong() >= deadline) {
                    lastDrainBudgetHit = true;
                    return;
                }
                // 压力较大时，按字节配额将恢复过程分散至约 60 帧，
                // 再用时间预算限制单帧开销。若此处限制条目数，
                // 反而会在队列最满时使处理速度最慢。
                if (pressure && destroyedBytes >= pressureByteQuota) return;
            }

            if (retiredInstance != null && (!meshEligible || preferInstance)) {
                RemixInstance instance = retiredInstance.instance();
                if (!instance.isDeleted()) {
                    instance.destroy();
                    nativeCalls.instanceRemoved();
                    destroyed++;
                }
                retiredInstances.removeFirst();

                RemixMesh mesh = retiredInstance.mesh();
                if (mesh != null && !mesh.isDeleted()) {
                    retiredMeshes.addLast(new RetiredMesh(
                            mesh, retirementFrame + 1, retiredInstance.estimatedBytes()));
                } else {
                    retiredMeshBytes = Math.max(0,
                            retiredMeshBytes - retiredInstance.estimatedBytes());
                }
                preferInstance = false;
                continue;
            }

            if (!retiredMesh.mesh().isDeleted()) {
                retiredMesh.mesh().destroy();
                nativeCalls.meshDestroyed();
                destroyed++;
                destroyedBytes += retiredMesh.estimatedBytes();
            }
            retiredMeshes.removeFirst();
            retiredMeshBytes = Math.max(0,
                    retiredMeshBytes - retiredMesh.estimatedBytes());
            preferInstance = true;
        }
    }
}
