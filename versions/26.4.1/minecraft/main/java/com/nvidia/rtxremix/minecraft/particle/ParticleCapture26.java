/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.particle.ParticleOwners.Slot;
import com.nvidia.rtxremix.minecraft.particle.RemixParticleRenderer.CaptureBucket;
import com.nvidia.rtxremix.minecraft.particle.RemixParticleRenderer.PreparedFrame;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.particle.SingleQuadParticle.Layer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.phys.Vec3;

/** 只在渲染线程读取已经插值的粒子帧，不遍历模拟线程的粒子队列。 */
public final class ParticleCapture26 implements AutoCloseable, QuadParticleRenderState.ParticleConsumer {
    private static final int SOOT = ParticleQuadWriter.packColor(ParticleTintPolicy.SOOT_GREY,
            ParticleTintPolicy.SOOT_GREY, ParticleTintPolicy.SOOT_GREY, 0);
    private static volatile boolean collecting;

    private final RenderOrigin origin;
    private final RemixParticleRenderer renderer;
    private final ParticleAtlasManager particles;
    private final ParticleAtlasManager items;
    private final ArrayList<Slot> untracked = new ArrayList<>();
    private int untrackedIndex;
    private PreparedFrame prepared;
    private boolean closed;

    private long frameId;
    private Vec3 camera;
    private CaptureBucket bucket;
    private CaptureBucket feedback;
    private List<Slot> owners;
    private int index;
    private ParticleQuadWriter.Basis basis;
    private float lastX, lastY, lastZ, lastW;

    public ParticleCapture26(RemixAPI api, RenderOrigin origin) {
        this.origin = origin;
        renderer = new RemixParticleRenderer(api, origin);
        particles = new ParticleAtlasManager(api, new ParticleAtlasSource26(AtlasIds.PARTICLES));
        items = new ParticleAtlasManager(api, new ParticleAtlasSource26(AtlasIds.ITEMS));
    }

    public static boolean collecting() {
        return collecting;
    }

    /** 原版稍后会清空提取状态。这里直接复用其四元数和颜色，准备完成后不再保存原版帧。 */
    public void begin(LevelRenderState frame) {
        if (closed) return;
        discardPrepared();
        collecting = true;
        camera = frame.cameraRenderState.pos;
        frameId = renderer.beginPreparation(origin.x(), origin.y(), origin.z());
        untrackedIndex = 0;
        try {
            var groups = frame.particlesRenderState.particles;
            for (int i = 0; i < groups.size(); i++) {
                if (!(groups.get(i) instanceof QuadParticleRenderState state) || state.isEmpty()) continue;
                var access = (ParticleOwners.Frame) state;
                for (Layer layer : state.layers()) {
                    owners = access.rtxremix$owners().slots(layer);
                    if (owners != null && owners.isEmpty()) continue;
                    index = 0;
                    bind(layer);
                    if (bucket != null) access.rtxremix$visit(layer, this);
                }
            }
            prepared = renderer.finishPreparation(frameId);
        } finally {
            camera = null;
            owners = null;
            bucket = null;
            feedback = null;
        }
    }

    private void bind(Layer layer) {
        var texture = layer.textureAtlasLocation();
        feedback = null;
        if (texture.equals(Layer.OPAQUE_TERRAIN.textureAtlasLocation())) {
            var blocks = BlockTextureManager.get();
            RemixMaterial material = blocks == null ? null : blocks.getAtlasMaterial(layer.translucent()
                    ? BlockTextureManager.L_TRANS : BlockTextureManager.L_CUTOUT);
            bucket = renderer.captureBucket(material, true);
            return;
        }
        ParticleAtlasManager atlas;
        if (texture.equals(Layer.OPAQUE_ITEMS.textureAtlasLocation())) {
            atlas = items;
        } else if (texture.equals(Layer.OPAQUE.textureAtlasLocation())) {
            atlas = particles;
        } else {
            bucket = null;
            return;
        }
        atlas.initialize();
        bucket = renderer.captureBucket(atlas.getMaterial(), false);
        if (atlas == particles) feedback = renderer.captureBucket(atlas.getFeedbackMaterial(), false);
    }

    @Override
    public void consume(float x, float y, float z, float qx, float qy, float qz, float qw, float scale,
                        float u0, float u1, float v0, float v1, int color, int lightCoords) {
        Slot slot = owners != null && index < owners.size() ? owners.get(index) : null;
        index++;
        // 切换世界后的首帧可能早于捕获开始，第三方也可以直接写入原版帧。
        if (slot == null) {
            if (untrackedIndex == untracked.size()) untracked.add(new Slot(false, false));
            slot = untracked.get(untrackedIndex++);
        }
        if (basis == null || lastX != qx || lastY != qy || lastZ != qz || lastW != qw) {
            basis = ParticleQuadWriter.basisFromCamera(qx, qy, qz, qw);
            lastX = qx;
            lastY = qy;
            lastZ = qz;
            lastW = qw;
        }
        // 26.4.1 已按相机相对坐标插值。恢复双精度世界坐标，交由共享写入器减去本帧原点。
        double wx = camera.x + x, wy = camera.y + y, wz = camera.z + z;
        int lower = HardcodedVertex.packHalf2x16(Math.min(u0, u1), Math.min(v0, v1));
        int upper = HardcodedVertex.packHalf2x16(Math.max(u0, u1), Math.max(v0, v1));
        renderer.capture(frameId, slot.feedback && feedback != null ? feedback : bucket, slot,
                wx, wy, wz, wx, wy, wz, 0, 0, scale, 1, basis,
                u0, v0, u1, v1, tint(color, slot.soot), lower, upper);
    }

    static int tint(int argb, boolean soot) {
        return soot ? (argb & 0xff000000) | SOOT : argb;
    }

    public void submit() {
        PreparedFrame current = prepared;
        prepared = null;
        // submit 在 finally 中释放已接管的缓冲区。
        renderer.submit(current);
    }

    private void discardPrepared() {
        if (prepared != null) {
            prepared.close();
            prepared = null;
        }
    }

    public void clear() {
        collecting = false;
        discardPrepared();
        renderer.cleanup();
        untracked.clear();
        particles.cleanup();
        items.cleanup();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        clear();
    }
}
