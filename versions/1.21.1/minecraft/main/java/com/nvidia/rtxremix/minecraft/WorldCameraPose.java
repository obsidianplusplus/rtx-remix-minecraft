/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.Transform;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

/** 当前帧的相机到世界变换，世界、手部模型和手持光源共用。仅渲染线程访问。 */
final class WorldCameraPose {
    private final Matrix4f inverseEffects = new Matrix4f();
    private final Matrix4f pose = new Matrix4f();
    final Transform cameraToWorld = new Transform();

    void captureEffects(Matrix4fc effects) {
        // 原版把受伤倾斜和行走晃动乘在投影右侧。相机到世界的变换需要它的逆矩阵。
        inverseEffects.set(effects).invertAffine();
    }

    void update(Vec3 eye, Quaternionfc rotation, RenderOrigin origin) {
        pose.translation(origin.relativeX(eye.x), origin.relativeY(eye.y), origin.relativeZ(eye.z))
                .rotate(rotation)
                .mulAffine(inverseEffects);
        // 下一次世界渲染若跳过原版投影设置，不能把上一帧的倾斜带过去。
        inverseEffects.identity();
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 4; column++) {
                cameraToWorld.set(row, column, pose.get(column, row));
            }
        }
    }
}
