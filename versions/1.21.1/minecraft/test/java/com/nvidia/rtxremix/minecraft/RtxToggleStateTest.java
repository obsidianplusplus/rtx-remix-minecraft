/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 各加载器共用的功能开关和启动失败回退逻辑。 */
class RtxToggleStateTest {

    @AfterEach
    void resetFlags() {
        publish(true, true, true, true, true, true, true);
    }

    @Test
    void worldIsInactiveWhenTheMasterToggleIsOff() {
        publish(false, true, true, true, true, true, true);

        assertFalse(MinecraftRuntime.isWorldActive());
    }

    @Test
    void unavailableRendererRestoresVanillaAndRejectsReactivation() {
        publish(true, false, true, false, true, true, false);
        MinecraftClientRuntime runtime = new MinecraftClientRuntime();
        runtime.onClientStarted(null);

        assertFalse(runtime.isRemixAvailable());
        assertTrue(runtime.sdkStatus().contains("d3d9.dll"));
        assertFalse(MinecraftRuntime.isRtxEnabled());
        assertFalse(MinecraftRuntime.isWorldActive());
        assertTrue(MinecraftRuntime.shouldDrawVanillaParticles());
        assertTrue(MinecraftRuntime.isWorldEnabled());
        assertFalse(MinecraftRuntime.isEntitiesEnabled());
        assertFalse(MinecraftRuntime.isSkyEnabled());

        runtime.setRtxEnabled(true);
        assertFalse(MinecraftRuntime.isRtxEnabled());
        assertTrue(RtxClientCommands.renderingStatus(true).getString().contains("原版渲染"));
        assertTrue(RtxClientCommands.renderingStatus(false).getString().contains("关闭"));
    }

    @Test
    void startupErrorsDistinguishMissingDependenciesFromMissingFiles() {
        assertTrue(MinecraftClientRuntime.describeStartupFailure(
                new UnsatisfiedLinkError("private path")).contains("原生库"));
        String failure = MinecraftClientRuntime.describeStartupFailure(
                new com.nvidia.rtxremix.RemixException("private path", 1));
        assertTrue(failure.contains("错误码 1"));
        assertFalse(failure.contains("private path"));
    }

    @Test
    void worldIsActiveOnlyWhenBothGatesAreOn() {
        publish(true, true, true, true, true, true, true);
        assertTrue(MinecraftRuntime.isWorldActive());

        publish(true, true, false, true, true, true, true);
        assertFalse(MinecraftRuntime.isWorldActive());
    }

    @Test
    void publishedFeatureStatePreservesEverySharedFlag() {
        publish(false, true, false, true, false, true, false);

        assertFalse(MinecraftRuntime.isRtxEnabled());
        assertTrue(MinecraftRuntime.isEntitiesEnabled());
        assertFalse(MinecraftRuntime.isWorldEnabled());
        assertTrue(MinecraftRuntime.isSkyEnabled());
        assertFalse(MinecraftRuntime.isBlockEntitiesEnabled());
        assertTrue(MinecraftRuntime.isParticlesEnabled());
        assertFalse(MinecraftRuntime.isFirstPersonSmokeEnabled());
    }

    private static void publish(
            boolean rtx,
            boolean entities,
            boolean world,
            boolean sky,
            boolean blockEntities,
            boolean particles,
            boolean firstPersonSmoke) {
        MinecraftRuntime.publishFeatureState(
                rtx, entities, world, sky, blockEntities, particles, firstPersonSmoke);
    }
}
