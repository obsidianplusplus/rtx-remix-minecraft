/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;

/** 捕获阶段使用的 {@link MultiBufferSource}。按图层收集模型顶点，供 Remix 提交实体，无需重复计算姿态。 */
public class RemixVertexConsumerProvider implements MultiBufferSource {

    /** 按首次请求顺序记录当前实体使用的图层和接收器。 */
    private RenderType[] activeLayers = new RenderType[8];
    private RemixCapturingConsumer[] activeConsumers = new RemixCapturingConsumer[8];
    private int activeCount;

    /** 复用池要求在下一次 beginEntity 之前用完当前结果。 */
    private final List<RemixCapturingConsumer> consumerPool = new ArrayList<>();

    /** 复用的结果缓冲区，仅在下一次 beginEntity 之前有效。 */
    private final List<CapturedLayer> resultBuffer = new ArrayList<>();

    /** 捕获几何所在的局部方块原点，参见 {@link #setBlockOrigin}。 */
    private int originX, originY, originZ;

    // 单次捕获的生命周期。

    /** 清理上次状态并开始捕获新实体。 */
    public void beginEntity() {
        for (int i = 0; i < activeCount; i++) {
            RemixCapturingConsumer consumer = activeConsumers[i];
            consumer.clear();
            consumerPool.add(consumer);
            activeConsumers[i] = null;
            activeLayers[i] = null;
        }
        activeCount = 0;
        originX = 0;
        originY = 0;
        originZ = 0;
    }

    /** 开始捕获后设置方块原点，使投影纹理在相邻方块上连续。 */
    public void setBlockOrigin(BlockPos pos) {
        originX = pos.getX();
        originY = pos.getY();
        originZ = pos.getZ();
    }

    /** 结束当前实体的捕获并返回所有图层。列表和接收器会在下一次捕获时复用。 */
    public List<CapturedLayer> endEntity() {
        resultBuffer.clear();
        for (int i = 0; i < activeCount; i++) {
            RemixCapturingConsumer consumer = activeConsumers[i];
            consumer.finishOpenVertex();
            // 长方体仅保存模型引用，顶点数为零的图层也可能包含有效部件。
            if (consumer.getVertexCount() > 0 || consumer.getPartCount() > 0) {
                CapturedLayer layer = consumer.capturedLayer();
                layer.bind(activeLayers[i]);
                resultBuffer.add(layer);
            }
        }
        // 保留活动集合，下一次调用 beginEntity 时再归还到池中。
        return resultBuffer;
    }

    // 为绘制图层分配接收器。

    @Override
    public VertexConsumer getBuffer(RenderType layer) {
        // 同一实体的左右手臂等部位可以复用同一图层的接收器。
        for (int i = 0; i < activeCount; i++) {
            if (activeLayers[i].equals(layer)) {
                return activeConsumers[i];
            }
        }

        Optional<ResourceLocation> texOpt = RenderLayerUtils.capturableTexture(layer);
        ResourceLocation textureId;
        if (texOpt.isPresent()) {
            textureId = texOpt.get();
        } else if (RenderLayerUtils.isCapturableUntexturedLayer(layer)) {
            // 拴绳和文字底板只有顶点颜色，使用共享的白色材质标识。
            textureId = RenderLayerUtils.UNTEXTURED_LAYER_ID;
        } else {
            // 跳过阴影、调试叠加层、线条、纯深度蒙版及忽略场景深度的文字。
            return NoOpVertexConsumer.INSTANCE;
        }

        EntityTopology topology = RenderLayerUtils.topology(layer)
                .orElse(EntityTopology.QUADS);
        boolean transientGeometry = RenderLayerUtils.isStreamedPerFrame(layer);
        RemixCapturingConsumer consumer;
        if (!consumerPool.isEmpty()) {
            consumer = consumerPool.remove(consumerPool.size() - 1);
            consumer.reinit(textureId, true, topology, transientGeometry);
        } else {
            consumer = new RemixCapturingConsumer(textureId, true, topology, transientGeometry);
        }
        if (EndPortalSurface.isSurfaceTexture(textureId)) {
            consumer.projectTexcoords(EndPortalSurface.TILE_BLOCKS,
                    EndPortalSurface.SIDE_TILE_HEIGHT_BLOCKS, originX, originY, originZ);
        }
        consumer.setLayerIndex(activeCount);
        if (activeCount == activeLayers.length) {
            activeLayers = Arrays.copyOf(activeLayers, activeCount * 2);
            activeConsumers = Arrays.copyOf(activeConsumers, activeCount * 2);
        }
        activeLayers[activeCount] = layer;
        activeConsumers[activeCount] = consumer;
        activeCount++;
        return consumer;
    }

    // 捕获结果。

    /** 单个实体渲染层的顶点视图，与池化的接收器一起复用，避免逐实体分配。 */
    public static final class CapturedLayer implements CapturedEntityLayer {
        private final RemixCapturingConsumer consumer;
        private RenderType renderLayer;
        private EntityTextureKey textureKey;

        CapturedLayer(RemixCapturingConsumer consumer) {
            this.consumer = consumer;
        }

        void bind(RenderType renderLayer) {
            if (this.renderLayer != renderLayer) {
                this.renderLayer = renderLayer;
                ResourceLocation id = consumer.getTextureId();
                textureKey = new EntityTextureKey(
                        id.getNamespace(), id.getPath(), id);
            }
        }

        @Override
        public EntityTextureKey textureId() { return textureKey; }
        public RenderType renderLayer() { return renderLayer; }
        public RemixCapturingConsumer consumer() { return consumer; }
        @Override
        public EntitySurfaceMode surfaceMode() {
            return RenderLayerUtils.surfaceMode(renderLayer);
        }
        @Override
        public CapturedEntityGeometry geometry() { return consumer; }
        public int vertexCount() { return consumer.getVertexCount(); }
        /** 实体首次请求图层的顺序，用于计算外壳偏移。 */
        public int layerIndex() { return consumer.getLayerIndex(); }
        /** 将顶点解释为三角形的方式。 */
        public EntityTopology topology() { return consumer.getTopology(); }
        /** 顶点是否每帧变化，变化时禁止网格池复用。 */
        public boolean transientGeometry() { return consumer.isTransientGeometry(); }
        @Override
        public boolean isVanillaPlayerSkinLayer(Object owner) {
            return owner instanceof Player
                    && renderLayer == RenderType.entityTranslucent(
                            consumer.getTextureId());
        }
    }

    // 为无法提交到 Remix 的图层提供空操作接收器。

    private static class NoOpVertexConsumer implements VertexConsumer {
        static final NoOpVertexConsumer INSTANCE = new NoOpVertexConsumer();
        @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }
}
