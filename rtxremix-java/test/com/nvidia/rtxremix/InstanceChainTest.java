/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;
import java.nio.file.Path;

/** 在独立 JVM 中调用真实 JNI 分配器。只加载桥接库，不创建窗口或图形设备。 */
public final class InstanceChainTest {
    public static void main(String[] args) throws ReflectiveOperationException {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        var constructor = RemixAPI.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var api = constructor.newInstance();
        var info = new InstanceInfo();
        info.boneTransformsExt = new InstanceInfoBoneTransformsEXT();
        info.boneTransformsExt.setBoneTransforms(new Transform[] {new Transform()});
        info.gpuInstancingExt = new InstanceInfoGpuInstancingEXT();
        info.gpuInstancingExt.transformData = ByteBuffer.allocateDirect(48);
        info.gpuInstancingExt.count = 1;
        info.blendExt = new InstanceInfoBlendEXT();

        for (int i = 0; i < 1000; i++) {
            long cached = info.blendExt.allocNative(0);
            try {
                // 未初始化的接口在构造三节点链之后拒绝绘制，仍需完整清理临时链。
                try {
                    api.drawInstance(info);
                    throw new AssertionError("未初始化时应拒绝绘制");
                } catch (RemixException expected) {
                    if (expected.getErrorCode() != ErrorCode.NOT_INITIALIZED) throw expected;
                }
                if (info.blendExt.nativePtr != cached) throw new AssertionError("缓存指针失效");
                long head = RemixBridge.allocGpuInstancingExt(info.gpuInstancingExt.transformData, 1, cached);
                RemixBridge.freeGpuInstancingHead(head);
            } finally {
                info.blendExt.freeNative();
            }
            if (info.blendExt.nativePtr != 0) throw new AssertionError("释放后仍持有指针");
        }
    }
}
