/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix4f;
import net.minecraft.client.renderer.block.model.BakedQuad;

/**
 * 将 1.20 的逐项输入交给共用的实体捕获器。旧版在法线之后还可以写入贴图坐标，
 * 只有收到 endVertex 时才能提交。保留矩阵重载，避免把手部和模型姿态烘进顶点。
 */
abstract class CaptureVertexInput implements VertexConsumer {
    private int defaultColor = 0xffffffff;

    protected final int initialVertexColor() {
        return defaultColor;
    }

    public abstract VertexConsumer addVertex(float x, float y, float z);
    public abstract VertexConsumer addVertex(PoseStack.Pose pose, float x, float y, float z);
    public abstract VertexConsumer addVertex(Matrix4f pose, float x, float y, float z);
    public abstract VertexConsumer setColor(int r, int g, int b, int a);
    public abstract VertexConsumer setColor(float r, float g, float b, float a);
    public abstract VertexConsumer setColor(int argb);
    public abstract VertexConsumer setUv(float u, float v);
    public abstract VertexConsumer setUv1(int u, int v);
    public abstract VertexConsumer setUv2(int u, int v);
    public abstract VertexConsumer setOverlay(int overlay);
    public abstract VertexConsumer setLight(int light);
    public abstract VertexConsumer setNormal(PoseStack.Pose pose, float x, float y, float z);
    public abstract VertexConsumer setNormal(float x, float y, float z);
    protected abstract void recordNormal(float x, float y, float z);
    protected abstract void flushOpenVertex();

    @Override
    public final VertexConsumer vertex(double x, double y, double z) {
        return addVertex((float) x, (float) y, (float) z);
    }

    public final VertexConsumer vertex(PoseStack.Pose pose, float x, float y, float z) {
        return addVertex(pose, x, y, z);
    }

    @Override
    public final VertexConsumer vertex(Matrix4f pose, float x, float y, float z) {
        return addVertex(pose, x, y, z);
    }

    @Override
    public final VertexConsumer color(int r, int g, int b, int a) {
        return setColor(r, g, b, a);
    }

    @Override
    public final VertexConsumer color(int argb) {
        return setColor(argb);
    }

    @Override
    public final VertexConsumer color(float r, float g, float b, float a) {
        return setColor(r, g, b, a);
    }

    @Override
    public final VertexConsumer uv(float u, float v) {
        return setUv(u, v);
    }

    @Override
    public final VertexConsumer overlayCoords(int u, int v) {
        return setUv1(u, v);
    }

    @Override
    public final VertexConsumer overlayCoords(int packed) {
        return setOverlay(packed);
    }

    @Override
    public final VertexConsumer uv2(int u, int v) {
        return setUv2(u, v);
    }

    @Override
    public final VertexConsumer uv2(int packed) {
        return setLight(packed);
    }

    public final VertexConsumer normal(PoseStack.Pose pose, float x, float y, float z) {
        return normal(x, y, z);
    }

    @Override
    public final VertexConsumer normal(float x, float y, float z) {
        recordNormal(x, y, z);
        return this;
    }

    @Override
    public final void endVertex() {
        flushOpenVertex();
    }

    @Override
    public final void defaultColor(int r, int g, int b, int a) {
        defaultColor = a << 24 | r << 16 | g << 8 | b;
    }

    @Override
    public final void unsetDefaultColor() {
        defaultColor = 0xffffffff;
    }

    // 旧版没有单独的透明度参数，默认绘制不透明的模型表面。
    public abstract void putBulkData(PoseStack.Pose pose, BakedQuad quad, float r, float g, float b,
                                     float alpha, int light, int overlay);
    public abstract void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float r,
                                     float g, float b, float alpha, int[] lights, int overlay, boolean colorize);

    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float r, float g, float b,
                            int light, int overlay) {
        putBulkData(pose, quad, r, g, b, 1.0f, light, overlay);
    }

    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float r, float g,
                            float b, int[] lights, int overlay, boolean colorize) {
        putBulkData(pose, quad, brightness, r, g, b, 1.0f, lights, overlay, colorize);
    }
}
