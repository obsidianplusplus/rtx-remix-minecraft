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

/** 模拟手持方块物品对应的点燃粒子，使手持火把与放置时表现一致。 */
public final class HeldItemFlame {

    /** 火把模型顶部的中心，采用方块局部坐标。 */
    static final float TIP_X = 0.5f;
    static final float TIP_Y = 0.625f;
    static final float TIP_Z = 0.5f;
    /** 火焰四边形中心高于尖端的距离，单位为格。 */
    static final float FLAME_RISE = 0.075f;

    /** 四边形半边长，单位为格。原版火焰粒子通常在 0.1 至 0.2 之间。 */
    static final float HALF_EXTENT = 0.14f;
    /** 第一人称火焰沿视轴朝相机移动的距离，采用方块局部坐标。 */
    static final float FIRST_PERSON_CAMERA_OFFSET = 0.05f;
    /** 第一人称火焰沿视线的深度比例，相对于原始锚点到眼睛的距离。 */
    static final float FIRST_PERSON_DEPTH_FRACTION = 1.04f;
    /** 闪烁时尺寸变化的峰值，相对于四边形半边长。 */
    static final float FLICKER_AMPLITUDE = 0.12f;
    /** 火焰上下浮动的最大距离，单位为格。 */
    static final float BOB_AMPLITUDE = 0.03f;

    private static final double TWO_PI = Math.PI * 2.0;

    private HeldItemFlame() {}

    /** 返回该物品放置后产生的发光粒子类型，没有时返回空值。 */
    public static SimpleParticleType particleFor(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
            return null;
        }
        Block block = blockItem.getBlock();
        if (!(block instanceof TorchBlock) || block instanceof RedstoneTorchBlock
                || block.defaultBlockState().getLightEmission() <= 0) {
            return null;
        }
        return ((TorchBlockAccessor) block).getParticle();
    }

    /** 判断当前绘制模式是否为第一或第三人称手持。 */
    public static boolean isHandMode(ItemDisplayContext mode) {
        return mode.firstPerson()
                || mode == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                || mode == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
    }

    /** 按手持模式计算朝向相机的偏移量。 */
    static float cameraOffset(ItemDisplayContext mode) {
        return mode.firstPerson() ? FIRST_PERSON_CAMERA_OFFSET : 0.0f;
    }

    /** 按手持模式计算沿视线的深度比例，取 1 时保持锚点不变。 */
    static float depthFraction(ItemDisplayContext mode) {
        return mode.firstPerson() ? FIRST_PERSON_DEPTH_FRACTION : 1.0f;
    }

    private static final Quaternionfc WORLD_FRAME = new Quaternionf();

    /** 确定火焰上升和烟雾飘动的参考系。世界中的持有者采用世界上方。 */
    static Quaternionfc riseFrame(ItemDisplayContext mode, Quaternionfc facing) {
        return mode.firstPerson() ? facing : WORLD_FRAME;
    }

    /** 根据以秒计的世界时间计算尺寸倍率，波动范围由闪烁振幅限定。 */
    static float flicker(double seconds, float phase) {
        return (float) (1.0 + FLICKER_AMPLITUDE * wave(seconds, phase));
    }

    /** 根据以秒计的世界时间计算纵向偏移，单位为格。 */
    static float bob(double seconds, float phase) {
        return (float) (BOB_AMPLITUDE * wave(seconds * 0.7, phase + 2.1f));
    }

    private static double wave(double seconds, float phase) {
        double t = seconds * TWO_PI;
        return 0.5 * Math.sin(t * 1.7 + phase)
                + 0.35 * Math.sin(t * 4.3 + 1.7 * phase)
                + 0.15 * Math.sin(t * 9.1 + 0.4 * phase);
    }

    /** 构造捕获空间中的火焰姿态。粒子以世界尺寸朝向观察者，抵消物品模型本身的缩放。 */
    static Matrix4f composePose(Matrix4f itemPose, float displayScale, Quaternionfc facing, Quaternionfc frame,
                                float flicker, float bob, float cameraOffset, Vector3fc eye, float depthFraction,
                                Vector3f anchor, Vector3f scale, Matrix4f dest) {
        itemPose.transformPosition(anchor.set(TIP_X, TIP_Y, TIP_Z));
        // 姿态为等比缩放，可沿任意轴读取比例。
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

    /** 将指定点移至从眼睛到该点连线上给定比例的位置。 */
    static void towardEye(Vector3f point, Vector3fc eye, float fraction) {
        point.sub(eye).mul(fraction).add(eye);
    }
}
