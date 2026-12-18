/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;

/**
 * 网格表面的三角形数据，包括以直接 ByteBuffer 提供的顶点、索引和可选的蒙皮数据，以及材质句柄。
 */
public class MeshInfoSurfaceTriangles {
    public static final int TEXCOORD_BOUNDS = 1 << 0;

    public ByteBuffer vertexBuffer;
    public int vertexCount;
    public ByteBuffer indexBuffer;
    public int indexCount;
    public long material;
    public int flags;
    public boolean skinning_hasvalue;
    public int skinning_bonesPerVertex;
    public ByteBuffer skinning_blendWeights;
    public int skinning_blendWeightsCount;
    public ByteBuffer skinning_blendIndices;
    public int skinning_blendIndicesCount;

    public MeshInfoSurfaceTriangles() {}
}
