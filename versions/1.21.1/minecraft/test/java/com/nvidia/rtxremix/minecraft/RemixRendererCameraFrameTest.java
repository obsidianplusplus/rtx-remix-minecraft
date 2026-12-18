/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.core.HostGraphicsIntegration;
import com.nvidia.rtxremix.core.RemixRendererSession;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import net.minecraft.client.Camera;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemixRendererCameraFrameTest {

    @Test
    void cameraFrameAdvancesOnlyWhenMinecraftWillRenderAWorld() {
        assertTrue(RemixRenderer.shouldAdvanceWorldRenderFrame(true, true, true));

        assertFalse(RemixRenderer.shouldAdvanceWorldRenderFrame(false, true, true));
        assertFalse(RemixRenderer.shouldAdvanceWorldRenderFrame(true, false, true));
        assertFalse(RemixRenderer.shouldAdvanceWorldRenderFrame(true, true, false));
    }

    @Test
    void cameraErrorsStayLocalToTheCameraUpdate() throws Exception {
        RemixRenderer renderer = renderer();
        Method update = RemixRenderer.class.getDeclaredMethod("updateCamera", Camera.class, float.class);
        update.setAccessible(true);
        for (RuntimeException error : new RuntimeException[] {
                new RemixException("camera failed"), new IllegalStateException("camera failed")}) {
            Camera camera = new Camera() {
                @Override
                public Vec3 getPosition() {
                    throw error;
                }
            };

            assertDoesNotThrow(() -> update.invoke(renderer, camera, 0.0f));
        }
    }

    @Test
    void mediumErrorsStayLocalToTheMediumUpdate() throws Exception {
        RemixRenderer renderer = renderer();
        Method update = RemixRenderer.class.getDeclaredMethod(
                "updateCameraMedium", Camera.class, Vec3.class, float.class, float.class);
        update.setAccessible(true);
        for (RuntimeException error : new RuntimeException[] {
                new RemixException("medium failed"), new IllegalStateException("medium failed")}) {
            Camera camera = new Camera() {
                @Override
                public FogType getFluidInCamera() {
                    throw error;
                }
            };

            assertDoesNotThrow(() -> update.invoke(renderer, camera, Vec3.ZERO, 0.0f, 0.0f));
        }
    }

    @Test
    void cameraRootIsRelativeToTheRenderOrigin() {
        var pose = new WorldCameraPose();
        Vec3 eye = new Vec3(1_000_000.3, 70.2, -1_000_000.3);
        var origin = new RenderOrigin((x, y, z) -> ErrorCode.SUCCESS);
        origin.update(new Object(), eye.x, eye.y, eye.z);
        pose.update(eye, new Quaternionf().rotationY((float) Math.PI), origin);
        assertEquals(eye.x, origin.x() + pose.cameraToWorld.get(0, 3), 1e-4);
        assertEquals(eye.y, origin.y() + pose.cameraToWorld.get(1, 3), 1e-4);
        assertEquals(eye.z, origin.z() + pose.cameraToWorld.get(2, 3), 1e-4);
        assertEquals(-1.0f, pose.cameraToWorld.get(2, 2), 1e-6f);
    }

    @Test
    void cameraAndHandRootUndoViewBobbingAndHurtRollExactlyOnce() {
        var pose = new WorldCameraPose();
        var origin = new RenderOrigin((x, y, z) -> ErrorCode.SUCCESS);
        var eye = new Vec3(13.2, 27.8, -6.7);
        var rotation = new Quaternionf().rotationYXZ(0.53f, -0.32f, 0.0f);
        var effects = new Matrix4f().rotateZ(0.23f).translate(0.04f, -0.02f, 0).rotateX(0.05f);
        var original = new Matrix4f(effects);
        pose.captureEffects(effects);
        assertEquals(original, effects);
        effects.identity();
        for (int frame = 0; frame < 2; frame++) {
            pose.update(eye, rotation, origin);
            // 原版视图乘以手部根变换应得到单位矩阵。第二帧没有晃动，上一帧的效果必须清空。
            var root = new Matrix4f();
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 4; col++) {
                    root.set(col, row, pose.cameraToWorld.get(row, col));
                }
            }
            var view = new Matrix4f(frame == 0 ? original : effects)
                    .rotate(new Quaternionf(rotation).conjugate())
                    .translate(-(float) eye.x, -(float) eye.y, -(float) eye.z);
            assertTrue(view.mul(root.determineProperties()).equals(new Matrix4f(), 1e-5f));
        }
    }

    private static RemixRenderer renderer() {
        return new RemixRenderer(new HostGraphicsIntegration() {
            @Override
            public StartupInfo prepareStartup() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void attach(RemixAPI api) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int acquireOutputTexture() {
                return 0;
            }

            @Override
            public void compositeOutput(int colorTexture, Runnable additionalHostPasses) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean present(RemixRendererSession session) {
                return false;
            }

            @Override
            public int depthTexture() {
                return 0;
            }

            @Override
            public void close() {
            }
        });
    }
}
