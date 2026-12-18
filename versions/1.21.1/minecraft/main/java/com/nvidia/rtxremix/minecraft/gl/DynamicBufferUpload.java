/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;

/** 原版动态顶点与索引缓冲区的上传策略。仅在容量不足时重新分配，其他上传复用已有存储。 */
public final class DynamicBufferUpload {
    /** 每个 VertexBuffer 分别持有其缓冲对象的容量记录。 */
    public static final class Storage {
        private int capacityBytes;

        /** 记录本次上传的字节数，返回是否需要重新分配空间。 */
        boolean claim(int sizeBytes) {
            if (sizeBytes <= capacityBytes) {
                return false;
            }
            capacityBytes = sizeBytes;
            return true;
        }

        int capacityBytes() {
            return capacityBytes;
        }
    }

    private DynamicBufferUpload() {
    }

    /** 判断此 OpenGL 用途是否走动态上传路径。 */
    public static boolean handles(int usage) {
        return usage == GL15.GL_DYNAMIC_DRAW;
    }

    /** 向指定目标上已绑定的缓冲对象上传数据。storage 必须对应当前绑定的对象。 */
    public static void upload(int target, ByteBuffer data, int usage, Storage storage) {
        if (storage.claim(data.remaining())) {
            GL15.glBufferData(target, data, usage);
        } else {
            GL15.glBufferSubData(target, 0L, data);
        }
    }
}
