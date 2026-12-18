/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * 验证方块破坏绘制中两项可独立测试的行为。
 *
 * <p>所有者标识决定裂纹能否跨帧复用场景实例。原版每帧为每个破坏中的方块分配新的
 * {@code BlockPos}，而提交器按所有者对象身份索引。绘制期间，同一位置必须映射到同一个标识，
 * 停止绘制后立即释放该标识。
 *
 * <p>投影器替代原版 {@code OverlayVertexConsumer}。在单位姿态下逐面核对两者的纹理坐标，
 * 并保证坐标早于法线到达，因为 {@link RemixCapturingConsumer} 会在收到法线时结束当前顶点。
 */
class RemixBlockDamagePassTest {

    private static final int OVERLAY = 0;
    private static final int LIGHT = 0;
    private static final float UV_TOLERANCE = 1.0e-6f;

    @AfterEach
    void clearRenderContext() {
        EntityRenderContext.get().reset();
    }

    // 所有者标识

    @Test
    void positionAbsentForAFrameLosesItsOwner() {
        RemixBlockDamagePass.PositionOwners owners = new RemixBlockDamagePass.PositionOwners();

        Object first = owners.ownerFor(42L);
        owners.endFrame();
        owners.endFrame();
        assertEquals(0, owners.size());

        Object again = owners.ownerFor(42L);
        assertNotSame(first, again);
    }

    @Test
    void onlyUnseenPositionsAreRetired() {
        RemixBlockDamagePass.PositionOwners owners = new RemixBlockDamagePass.PositionOwners();

        Object kept = owners.ownerFor(1L);
        owners.ownerFor(2L);
        owners.endFrame();
        Object seenAgain = owners.ownerFor(1L);
        owners.endFrame();

        assertSame(kept, seenAgain);
        assertEquals(1, owners.size());
    }

    // 裂纹投影

    @Test
    void projectionMatchesVanillaOverlayConsumerOnEveryFace() {
        for (Direction face : Direction.values()) {
            Recorder vanillaOut = new Recorder();
            VertexConsumer vanilla = new SheetedDecalTextureGenerator(
                    vanillaOut, new PoseStack().last(), 1.0F);
            Recorder projectorOut = new Recorder();
            VertexConsumer projector = new RemixBlockDamagePass.CrackProjector().target(projectorOut);

            feedFace(vanilla, face);
            feedFace(projector, face);

            List<Recorder.Vertex> expected = vanillaOut.finish();
            List<Recorder.Vertex> actual = projectorOut.finish();
            assertEquals(4, expected.size(), face.toString());
            assertEquals(expected.size(), actual.size(), face.toString());
            for (int i = 0; i < expected.size(); i++) {
                Recorder.Vertex e = expected.get(i);
                Recorder.Vertex a = actual.get(i);
                String where = face + " vertex " + i;
                assertEquals(e.x(), a.x(), where);
                assertEquals(e.y(), a.y(), where);
                assertEquals(e.z(), a.z(), where);
                assertEquals(e.color(), a.color(), where);
                assertEquals(e.u(), a.u(), UV_TOLERANCE, where);
                assertEquals(e.v(), a.v(), UV_TOLERANCE, where);
                assertEquals(e.nx(), a.nx(), where);
                assertEquals(e.ny(), a.ny(), where);
                assertEquals(e.nz(), a.nz(), where);
            }
        }
    }

    @Test
    void projectedUvIsPresentWhenTheCapturingConsumerClosesTheVertex() {
        EntityRenderContext.get().begin(true);
        Recorder vanillaOut = new Recorder();
        feedFace(new SheetedDecalTextureGenerator(vanillaOut, new PoseStack().last(), 1.0F), Direction.NORTH);
        List<Recorder.Vertex> expected = vanillaOut.finish();

        RemixCapturingConsumer capture = new RemixCapturingConsumer(null, true);
        feedFace(new RemixBlockDamagePass.CrackProjector().target(capture), Direction.NORTH);
        capture.finishOpenVertex();

        assertEquals(4, capture.getVertexCount());
        assertEquals(1, capture.getPartCount());
        for (int i = 0; i < 4; i++) {
            assertEquals(expected.get(i).u(), capture.getTu()[i], UV_TOLERANCE, "u of vertex " + i);
            assertEquals(expected.get(i).v(), capture.getTv()[i], UV_TOLERANCE, "v of vertex " + i);
        }
    }

    /**
     * 按 {@code VertexConsumer.quad} 的默认逐元素方式传入单位立方体一个面的四个角。
     * 使用方块模型自身的图集坐标和经过染色、明暗处理的颜色，裂纹不能继承该颜色。
     */
    private static void feedFace(VertexConsumer consumer, Direction face) {
        Vector3f n = face.step();
        Vector3f tangent = Math.abs(n.y) > 0.5f ? new Vector3f(1, 0, 0) : new Vector3f(0, 1, 0);
        Vector3f bitangent = new Vector3f(n).cross(tangent).normalize();
        tangent = new Vector3f(bitangent).cross(n).normalize();
        Vector3f center = new Vector3f(0.5f).add(new Vector3f(n).mul(0.5f));
        int[][] corners = {{-1, -1}, {-1, 1}, {1, 1}, {1, -1}};
        for (int i = 0; i < corners.length; i++) {
            Vector3f p = new Vector3f(center)
                    .add(new Vector3f(tangent).mul(0.5f * corners[i][0]))
                    .add(new Vector3f(bitangent).mul(0.5f * corners[i][1]));
            int shadedTint = 0xFF3080C0 - i;
            consumer.addVertex(p.x, p.y, p.z, shadedTint, 0.25f + 0.1f * i, 0.75f,
                    OVERLAY, LIGHT, n.x, n.y, n.z);
        }
    }

    /** 无论各元素按何种顺序到达，都记录每个顶点各元素的最终值。 */
    private static final class Recorder implements VertexConsumer {
        record Vertex(float x, float y, float z, int color, float u, float v,
                      float nx, float ny, float nz) {}

        private final List<Vertex> vertices = new ArrayList<>();
        private boolean open;
        private float x, y, z, u, v, nx, ny, nz;
        private int color;

        List<Vertex> finish() {
            flush();
            return vertices;
        }

        private void flush() {
            if (open) {
                vertices.add(new Vertex(x, y, z, color, u, v, nx, ny, nz));
            }
            open = false;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            flush();
            open = true;
            this.x = x; this.y = y; this.z = z;
            color = 0;
            u = 0; v = 0;
            nx = 0; ny = 0; nz = 0;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            color = (alpha << 24) | (red << 16) | (green << 8) | blue;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.u = u; this.v = v;
            return this;
        }

        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            nx = x; ny = y; nz = z;
            return this;
        }
    }
}
