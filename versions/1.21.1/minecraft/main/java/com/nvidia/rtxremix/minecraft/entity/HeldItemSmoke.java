/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** 模拟放置火把的烟雾粒子。以世界时间确定每个槽位的状态，不保存跨帧粒子实体。 */
final class HeldItemSmoke {

    /** 每个槽位在一个周期内生成一缕烟，合计每八个游戏刻生成一次。 */
    static final int SLOTS = 3;
    static final int PERIOD_TICKS = 24;
    /** 寿命下限沿用原版。手持烟雾随手移动，因此上限小于原版的四十刻。 */
    static final int MIN_LIFETIME_TICKS = 8;
    static final int MAX_LIFETIME_TICKS = 16;

    // 运动参数来自 FireSmokeParticle、AscendingParticle 和 Particle。
    static final float DRAG_PER_TICK = 0.96f;
    /** 重力系数为 -0.1，乘以 -0.04 后产生向上加速度。 */
    static final float RISE_PER_TICK = 0.004f;
    /** 原版上升粒子对随机初速度使用的缩放系数。 */
    static final float VELOCITY_MULTIPLIER = 0.1f;
    /** 朝向相机的粒子尺寸在 0.1 到 0.2 之间，再乘以上升粒子的 0.75 倍缩放。 */
    static final float MIN_HALF_EXTENT = 0.075f;
    static final float MAX_HALF_EXTENT = 0.15f;
    /** 手持烟雾的顶点不透明度，降低近距离第一人称烟雾对视野的遮挡。 */
    static final float OPACITY = 0.75f;
    /** 休眠槽位保留极小但非零的半边长，既避免光线命中也避免奇异变换。 */
    static final float DORMANT_HALF_EXTENT = 1.0e-4f;
    /** 以游戏刻偏移两手的生成相位，避免同时冒烟。 */
    private static final float PHASE_TICKS = 5.3f;

    /** 某个时刻一个槽位的状态，位置相对于火焰中心，单位为格。 */
    static final class Puff {
        boolean alive;
        float x, y, z;
        float halfExtent;
        int age;
        int maxAge;
    }

    private HeldItemSmoke() {}

    /** 按手持模式判断是否显示烟雾，只有第一人称单独提供开关。 */
    static boolean showsFor(ItemDisplayContext mode, boolean firstPersonSmokeEnabled) {
        return !mode.firstPerson() || firstPersonSmokeEnabled;
    }

    /** 按世界时间计算每个槽位，包括本帧未激活的槽位，避免复用旧状态。 */
    static int evaluate(double ticks, float phase, Puff[] out) {
        int live = 0;
        double shifted = ticks + phase * PHASE_TICKS;
        for (int slot = 0; slot < SLOTS; slot++) {
            double slotTime = shifted + slot * ((double) PERIOD_TICKS / SLOTS);
            long cycle = (long) Math.floor(slotTime / PERIOD_TICKS);
            float age = (float) (slotTime - cycle * (double) PERIOD_TICKS);
            long seed = seed(slot, cycle, phase);
            int maxAge = MIN_LIFETIME_TICKS
                    + (int) (unit(seed, 0) * (MAX_LIFETIME_TICKS - MIN_LIFETIME_TICKS + 1));
            if (age < maxAge) {
                fill(out[slot], seed, age, maxAge);
                live++;
            } else {
                park(out[slot]);
            }
        }
        return live;
    }

    private static void fill(Puff puff, long seed, float age, int maxAge) {
        // 仿照原版零初速度粒子构造函数，叠加随机方向、速度及固定上升偏移。
        float dx = (unit(seed, 1) * 2.0f - 1.0f) * 0.4f;
        float dy = (unit(seed, 2) * 2.0f - 1.0f) * 0.4f;
        float dz = (unit(seed, 3) * 2.0f - 1.0f) * 0.4f;
        float speed = (unit(seed, 4) + unit(seed, 5) + 1.0f) * 0.15f;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float vx = dx / length * speed * 0.4f * VELOCITY_MULTIPLIER;
        float vy = (dy / length * speed * 0.4f + 0.1f) * VELOCITY_MULTIPLIER;
        float vz = dz / length * speed * 0.4f * VELOCITY_MULTIPLIER;

        // 按原版顺序计算重力、位移和阻力。先积分完整游戏刻，再插值不足一刻的部分。
        int wholeTicks = (int) age;
        float partial = age - wholeTicks;
        float x = 0.0f, y = 0.0f, z = 0.0f;
        for (int tick = 0; tick < wholeTicks; tick++) {
            vy += RISE_PER_TICK;
            x += vx; y += vy; z += vz;
            vx *= DRAG_PER_TICK; vy *= DRAG_PER_TICK; vz *= DRAG_PER_TICK;
        }
        vy += RISE_PER_TICK;
        puff.alive = true;
        puff.x = x + vx * partial;
        puff.y = y + vy * partial;
        puff.z = z + vz * partial;

        float scale = 0.1f * (unit(seed, 6) * 0.5f + 0.5f) * 2.0f * 0.75f;
        puff.halfExtent = scale * Math.min(1.0f, age / maxAge * 32.0f);
        puff.age = wholeTicks;
        puff.maxAge = maxAge;
    }

    private static void park(Puff puff) {
        puff.alive = false;
        puff.x = 0.0f;
        puff.y = 0.0f;
        puff.z = 0.0f;
        puff.halfExtent = DORMANT_HALF_EXTENT;
        puff.age = 0;
        puff.maxAge = 1;
    }

    /** 在捕获空间中构造按世界尺寸显示的单位烟雾四边形姿态。 */
    static Matrix4f composePose(Matrix4f itemPose, float displayScale, Quaternionfc facing, Quaternionfc frame,
                                Puff puff, float cameraOffset, Vector3fc eye, float depthFraction,
                                Vector3f anchor, Vector3f scale, Matrix4f dest) {
        itemPose.transformPosition(anchor.set(
                HeldItemFlame.TIP_X, HeldItemFlame.TIP_Y, HeldItemFlame.TIP_Z));
        float itemScale = itemPose.getScale(scale).x;
        float worldScale = itemScale / displayScale;
        anchor.add(frame.transform(
                scale.set(puff.x, HeldItemFlame.FLAME_RISE + puff.y, puff.z).mul(worldScale)));
        anchor.add(facing.transform(scale.set(0.0f, 0.0f, cameraOffset * itemScale)));
        float depth = eye == null ? 1.0f : depthFraction;
        if (eye != null) HeldItemFlame.towardEye(anchor, eye, depth);
        return dest.translation(anchor)
                .rotate(facing)
                .scale(puff.halfExtent * worldScale * depth);
    }

    private static long seed(int slot, long cycle, float phase) {
        return mix(cycle * 0x9E3779B97F4A7C15L + slot * 0xC2B2AE3D27D4EB4FL
                + Float.floatToIntBits(phase));
    }

    /** 从种子的指定随机序列生成大于等于零且小于一的均匀随机数。 */
    private static float unit(long seed, int index) {
        long bits = mix(seed + index * 0x165667B19E3779F9L);
        return (bits >>> 40) * 0x1.0p-24f;
    }

    /** 使用 SplitMix64 的末轮混合函数。 */
    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }
}
