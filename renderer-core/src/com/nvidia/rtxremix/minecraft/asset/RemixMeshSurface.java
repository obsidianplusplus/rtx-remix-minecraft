/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** 单个网格表面的中间数据，与 JNI 创建网格时所需的三角形描述对应。 */
public class RemixMeshSurface {

    private final RemixMaterial material;

    private ByteBuffer vertexData;
    private int vertexCount;
    private ByteBuffer indexData;
    private int indexCount;
    private int flags;

    private HardcodedVertex[] structuredVertices;
    private int structuredVertexCount;
    private int[] structuredIndices;
    private int structuredIndexCount;

    private final List<ByteBuffer> extraNativeBuffers = new ArrayList<>();

    public RemixMeshSurface(RemixMaterial material) {
        this.material = material;
    }

    /** 地形路径直接传入准备好的原生顶点缓冲区。 */
    public RemixMeshSurface setVertexData(ByteBuffer buf, int count) {
        this.vertexData = buf;
        this.vertexCount = count;
        return this;
    }

    /** 地形路径直接传入准备好的原生索引缓冲区。 */
    public RemixMeshSurface setIndexData(ByteBuffer buf, int count) {
        this.indexData = buf;
        this.indexCount = count;
        return this;
    }

    /** 设置表面三角形描述中的标志位。 */
    public RemixMeshSurface setFlags(int flags) {
        this.flags = flags;
        return this;
    }

    /** 实体路径传入结构化顶点数组。 */
    public RemixMeshSurface setVertices(HardcodedVertex[] vertices) {
        this.structuredVertices = vertices;
        this.structuredVertexCount = vertices.length;
        return this;
    }

    /** 使用可复用顶点数组中的有效前缀。 */
    public RemixMeshSurface setVertices(HardcodedVertex[] vertices, int count) {
        this.structuredVertices = vertices;
        this.structuredVertexCount = count;
        return this;
    }

    /** 实体路径传入索引数组。 */
    public RemixMeshSurface setIndices(int[] indices) {
        this.structuredIndices = indices;
        this.structuredIndexCount = indices.length;
        return this;
    }

    /** 使用可复用索引数组中的有效前缀。 */
    public RemixMeshSurface setIndices(int[] indices, int count) {
        this.structuredIndices = indices;
        this.structuredIndexCount = count;
        return this;
    }

    /** 按 HardcodedVertex 的原生布局写入一个顶点。 */
    public static void putVertex(ByteBuffer buf,
                                 float px, float py, float pz,
                                 float nx, float ny, float nz,
                                 float u, float v,
                                 int color, int texcoordBoundsMin, int texcoordBoundsMax) {
        buf.putFloat(px).putFloat(py).putFloat(pz);
        buf.putFloat(nx).putFloat(ny).putFloat(nz);
        buf.putFloat(u).putFloat(v);
        buf.putInt(color);
        buf.putInt(texcoordBoundsMin);
        buf.putInt(texcoordBoundsMax);
        buf.putInt(0).putInt(0).putInt(0).putInt(0).putInt(0);
    }

    /** 根据复用数组中前 count 个索引构建索引缓冲区。 */
    public RemixMeshSurface setIndexDataFrom(int[] indices, int count) {
        ByteBuffer iBuf = DirectBufferPool.acquire(count * Integer.BYTES);
        for (int i = 0; i < count; i++) {
            iBuf.putInt(indices[i]);
        }
        iBuf.flip();
        this.indexData = iBuf;
        this.indexCount = count;
        return this;
    }

    /** 登记额外分配的字节缓冲区，以便统一管理其生命周期。 */
    public RemixMeshSurface addNativeBuffer(ByteBuffer buf) {
        extraNativeBuffers.add(buf);
        return this;
    }

    public RemixMaterial getMaterial() { return material; }

    /** 转换为创建网格所需的 JNI 桥接结构。 */
    MeshInfoSurfaceTriangles toNative() {
        MeshInfoSurfaceTriangles surf = new MeshInfoSurfaceTriangles();

        if (structuredVertices != null) {
            int stride = HardcodedVertex.STRIDE;
            ByteBuffer vBuf = DirectBufferPool.acquire(structuredVertexCount * stride);
            for (int i = 0; i < structuredVertexCount; i++) {
                structuredVertices[i].writeTo(vBuf);
            }
            vBuf.flip();
            surf.vertexBuffer = vBuf;
            surf.vertexCount = structuredVertexCount;
            extraNativeBuffers.add(vBuf);
        } else if (vertexData != null) {
            surf.vertexBuffer = vertexData;
            surf.vertexCount = vertexCount;
        }

        if (structuredIndices != null) {
            ByteBuffer iBuf = DirectBufferPool.acquire(structuredIndexCount * 4);
            for (int i = 0; i < structuredIndexCount; i++) {
                iBuf.putInt(structuredIndices[i]);
            }
            iBuf.flip();
            surf.indexBuffer = iBuf;
            surf.indexCount = structuredIndexCount;
            extraNativeBuffers.add(iBuf);
        } else if (indexData != null) {
            surf.indexBuffer = indexData;
            surf.indexCount = indexCount;
        }

        surf.material = material.getHandle();
        surf.flags = flags;
        return surf;
    }

    /** 收集所有原生字节缓冲区，供生命周期管理。 */
    List<ByteBuffer> collectNativeBuffers() {
        List<ByteBuffer> buffers = new ArrayList<>();
        if (vertexData != null) buffers.add(vertexData);
        if (indexData != null) buffers.add(indexData);
        buffers.addAll(extraNativeBuffers);
        return buffers;
    }

    long estimatedNativeBytes() {
        long bytes = structuredVertices != null
                ? (long) structuredVertexCount * HardcodedVertex.STRIDE
                : (long) vertexCount * HardcodedVertex.STRIDE;
        bytes += structuredIndices != null
                ? (long) structuredIndexCount * Integer.BYTES
                : (long) indexCount * Integer.BYTES;
        return bytes;
    }

    /** 释放所有数据引用并归还池化的直接缓冲区。 */
    public void disposeData() {
        DirectBufferPool.release(vertexData);
        DirectBufferPool.release(indexData);
        for (ByteBuffer b : extraNativeBuffers) DirectBufferPool.release(b);
        vertexData = null;
        indexData = null;
        structuredVertices = null;
        structuredVertexCount = 0;
        structuredIndices = null;
        structuredIndexCount = 0;
        extraNativeBuffers.clear();
    }
}
