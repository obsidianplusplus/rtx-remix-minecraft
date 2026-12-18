/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.mixin.TorchBlockAccessor;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.TorchBlock;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** 手持方块不会触发原版随机显示刻。按物品姿态在火把顶端补上朝向相机的火焰，复用单位四边形。 */
public final class HeldItemFlame {

    static final float TIP_X = 0.5f;
    static final float TIP_Y = 0.625f;
    static final float TIP_Z = 0.5f;

    // 锚点放在火把顶部正上方，避免四边形被实体模型完全遮挡。
    static final float FLAME_RISE = 0.075f;

    static final float HALF_EXTENT = 0.14f;

    // 仅对第一人称施加朝向镜头的偏移，旁观者不应看到火焰在物品前方漂浮。
    static final float FIRST_PERSON_CAMERA_OFFSET = 0.05f;

    // 第一人称的手持模型有独立投影，沿视线校正深度以保持火焰和物品重叠。
    static final float FIRST_PERSON_DEPTH_FRACTION = 1.04f;

    static final float FLICKER_AMPLITUDE = 0.12f;

    static final float BOB_AMPLITUDE = 0.03f;

    private static final double TWO_PI = Math.PI * 2.0;

    private HeldItemFlame() {}

    public static SimpleParticleType particleFor(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
            return null;
        }
        Block block = blockItem.getBlock();
        if (!(block instanceof TorchBlock) || block instanceof RedstoneTorchBlock
                || block.defaultBlockState().getLightEmission() <= 0) {
            return null;
        }
        return ((TorchBlockAccessor) block).getParticle() instanceof SimpleParticleType flame ? flame : null;
    }

    public static boolean isHandMode(ItemDisplayContext mode) {
        return mode.firstPerson()
                || mode == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                || mode == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
    }

    static float cameraOffset(ItemDisplayContext mode) {
        return mode.firstPerson() ? FIRST_PERSON_CAMERA_OFFSET : 0.0f;
    }

    static float depthFraction(ItemDisplayContext mode) {
        return mode.firstPerson() ? FIRST_PERSON_DEPTH_FRACTION : 1.0f;
    }

    private static final Quaternionfc WORLD_FRAME = new Quaternionf();

    static Quaternionfc riseFrame(ItemDisplayContext mode, Quaternionfc facing) {
        return mode.firstPerson() ? facing : WORLD_FRAME;
    }

    static float flicker(double seconds, float phase) {
        return (float) (1.0 + FLICKER_AMPLITUDE * wave(seconds, phase));
    }

    static float bob(double seconds, float phase) {
        return (float) (BOB_AMPLITUDE * wave(seconds * 0.7, phase + 2.1f));
    }

    private static double wave(double seconds, float phase) {
        double t = seconds * TWO_PI;
        return 0.5 * Math.sin(t * 1.7 + phase)
                + 0.35 * Math.sin(t * 4.3 + 1.7 * phase)
                + 0.15 * Math.sin(t * 9.1 + 0.4 * phase);
    }

    // 先在物品局部空间取锚点，再应用相机朝向。闪烁和摆动仅更新矩阵。
    static Matrix4f composePose(Matrix4f itemPose, float displayScale, Quaternionfc facing, Quaternionfc frame,
                                float flicker, float bob, float cameraOffset, Vector3fc eye, float depthFraction,
                                Vector3f anchor, Vector3f scale, Matrix4f dest) {
        itemPose.transformPosition(anchor.set(TIP_X, TIP_Y, TIP_Z));

        float itemScale = itemPose.getScale(scale).x;
        float worldScale = itemScale / displayScale;
        anchor.add(frame.transform(scale.set(0.0f, FLAME_RISE * worldScale, 0.0f)));
        anchor.add(facing.transform(scale.set(0.0f, 0.0f, cameraOffset * itemScale)));
        float depth = eye == null ? 1.0f : depthFraction;
        if (eye != null) towardEye(anchor, eye, depth);
        float depthScale = worldScale * depth;
        return dest.translation(anchor)
                .rotate(facing)
                .translate(0.0f, bob * depthScale, 0.0f)
                .scale(HALF_EXTENT * depthScale * flicker);
    }

    static void towardEye(Vector3f point, Vector3fc eye, float fraction) {
        point.sub(eye).mul(fraction).add(eye);
    }
}
