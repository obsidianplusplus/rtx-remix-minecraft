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

/** 按渲染层分派实体顶点，忽略附魔光泽等不会产生额外实体表面的层。 */
public class RemixVertexConsumerProvider implements MultiBufferSource {

    private RenderType[] activeLayers = new RenderType[8];
    private RemixCapturingConsumer[] activeConsumers = new RemixCapturingConsumer[8];
    private int activeCount;

    private final List<RemixCapturingConsumer> consumerPool = new ArrayList<>();

    private final List<CapturedLayer> resultBuffer = new ArrayList<>();

    private int originX, originY, originZ;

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

    public void setBlockOrigin(BlockPos pos) {
        originX = pos.getX();
        originY = pos.getY();
        originZ = pos.getZ();
    }

    public List<CapturedLayer> endEntity() {
        resultBuffer.clear();
        for (int i = 0; i < activeCount; i++) {
            RemixCapturingConsumer consumer = activeConsumers[i];
            consumer.finishOpenVertex();

            if (consumer.getVertexCount() > 0 || consumer.getPartCount() > 0) {
                CapturedLayer layer = consumer.capturedLayer();
                layer.bind(activeLayers[i]);
                resultBuffer.add(layer);
            }
        }

        return resultBuffer;
    }

    @Override
    public VertexConsumer getBuffer(RenderType layer) {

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

            textureId = RenderLayerUtils.UNTEXTURED_LAYER_ID;
        } else {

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

        public int layerIndex() { return consumer.getLayerIndex(); }

        public EntityTopology topology() { return consumer.getTopology(); }

        public boolean transientGeometry() { return consumer.isTransientGeometry(); }
        @Override
        public boolean isVanillaPlayerSkinLayer(Object owner) {
            return owner instanceof Player
                    && renderLayer == RenderType.entityTranslucent(
                            consumer.getTextureId());
        }
    }

    // 不生成几何的渲染层也要接收完整的原版顶点协议，避免污染相邻层。
    private static class NoOpVertexConsumer implements VertexConsumer {
        @Override public void endVertex() {}
        @Override public void defaultColor(int r, int g, int b, int a) {}
        @Override public void unsetDefaultColor() {}
        static final NoOpVertexConsumer INSTANCE = new NoOpVertexConsumer();
        @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer uv(float u, float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
    }
}
