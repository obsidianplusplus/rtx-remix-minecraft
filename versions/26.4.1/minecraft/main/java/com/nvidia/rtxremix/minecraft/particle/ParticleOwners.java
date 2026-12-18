/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.particle.AttackSweepParticle;
import net.minecraft.client.particle.HeartParticle;
import net.minecraft.client.particle.NoteParticle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SingleQuadParticle.Layer;
import net.minecraft.client.particle.SmokeParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState.ParticleConsumer;

/** 原版的粒子帧只保留按层排列的顶点参数。同步记录各四边形的持久身份，避免粒子消失时后续粒子全部换槽。 */
public final class ParticleOwners {
    public interface Frame {
        ParticleOwners rtxremix$owners();
        void rtxremix$visit(Layer layer, ParticleConsumer consumer);
    }

    public interface Identity {
        Slot rtxremix$slot();
    }

    /** 仅持有 Remix 分组及槽号，不能让上一帧的网格间接保留粒子和旧世界。 */
    public static final class Slot implements RemixParticleStateAccess {
        final boolean soot;
        final boolean feedback;
        private Slot next;
        private Object bucket;
        private int slot = -1;

        public Slot(SingleQuadParticle owner) {
            this(owner instanceof SmokeParticle, owner instanceof HeartParticle
                    || owner instanceof AttackSweepParticle || owner instanceof NoteParticle);
        }

        Slot(boolean soot, boolean feedback) {
            this.soot = soot;
            this.feedback = feedback;
        }

        Slot next() {
            if (next == null) next = new Slot(soot, feedback);
            return next;
        }

        @Override public Object rtxremix$getParticleBucket() { return bucket; }
        @Override public void rtxremix$setParticleBucket(Object value) { bucket = value; }
        @Override public int rtxremix$getParticleSlot() { return slot; }
        @Override public void rtxremix$setParticleSlot(int value) { slot = value; }
    }

    private final Map<Layer, List<Slot>> byLayer = new IdentityHashMap<>();
    private Slot current;
    private boolean consumed;

    public void enter(Slot first) {
        current = first;
        consumed = false;
    }

    public void record(Layer layer) {
        if (consumed && current != null) current = current.next();
        consumed = true;
        byLayer.computeIfAbsent(layer, ignored -> new ArrayList<>()).add(current);
    }

    List<Slot> slots(Layer layer) {
        return byLayer.get(layer);
    }

    public void clear() {
        current = null;
        byLayer.values().forEach(List::clear);
    }
}
