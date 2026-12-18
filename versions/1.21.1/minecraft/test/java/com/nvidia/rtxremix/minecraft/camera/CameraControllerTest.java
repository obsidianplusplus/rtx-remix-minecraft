/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CameraControllerTest {

    @Test
    void resetSessionClearsWorldScopedState() {
        CameraController controller = new CameraController();
        controller.arm("demo");

        controller.resetSession();

        assertEquals(CameraController.State.IDLE, controller.state());
        assertEquals("相机：空闲", controller.status());
        assertNull(controller.loadedPath());
        assertNull(controller.loadedPathName());
        assertEquals("", controller.lastError());
    }

    @Test
    void playbackStatusExplainsClockMovementAndOnlyShowsTimeClockLag() {
        String timeStatus = CameraController.formatPlaybackClockStatus(
                CameraPlaybackMode.TIME,
                50_000_000L,
                20_000_000L,
                30_000_000L
        );
        assertEquals(
                " | 计时模式 time | 原始帧耗时 50.000ms | 相机推进 20.000ms"
                        + " | 平滑延迟 0.030s",
                timeStatus
        );

        String fixedStatus = CameraController.formatPlaybackClockStatus(
                CameraPlaybackMode.FIXED_60,
                50_000_000L,
                17_000_000L,
                30_000_000L
        );
        assertEquals(
                " | 计时模式 fixed-60 | 原始帧耗时 50.000ms | 相机推进 17.000ms",
                fixedStatus
        );

        String caughtUpTimeStatus = CameraController.formatPlaybackClockStatus(
                CameraPlaybackMode.TIME,
                16_000_000L,
                16_000_000L,
                0L
        );
        assertEquals(
                " | 计时模式 time | 原始帧耗时 16.000ms | 相机推进 16.000ms",
                caughtUpTimeStatus
        );
    }

    @Test
    void seekingActivePlaybackToTheEndpointCompletesImmediately() {
        assertEquals(
                CameraController.State.PLAYING,
                CameraController.stateAfterSeek(
                        CameraController.State.PLAYING,
                        999L,
                        1_000L
                )
        );
        assertEquals(
                CameraController.State.IDLE,
                CameraController.stateAfterSeek(
                        CameraController.State.PLAYING,
                        1_000L,
                        1_000L
                )
        );
        assertEquals(
                CameraController.State.IDLE,
                CameraController.stateAfterSeek(
                        CameraController.State.PAUSED,
                        2_000L,
                        1_000L
                )
        );
        assertEquals(
                CameraController.State.IDLE,
                CameraController.stateAfterSeek(
                        CameraController.State.IDLE,
                        1_000L,
                        1_000L
                )
        );
    }

    @Test
    void recordingCoalescesCatchUpTicksWithoutMovingTimeBackwards() {
        List<CameraPath.Waypoint> waypoints = new ArrayList<>();
        CameraController.storeRecordingWaypoint(waypoints, waypoint(0, 0));

        // 按键后紧接着客户端刻时也应保留零时刻的姿态，避免生成过短的第一段。
        CameraController.storeRecordingWaypoint(waypoints, waypoint(2, 1));
        assertEquals(List.of(waypoint(0, 0)), waypoints);

        CameraController.storeRecordingWaypoint(waypoints, waypoint(50, 1));
        CameraController.storeRecordingWaypoint(waypoints, waypoint(52, 2));
        assertEquals(List.of(waypoint(0, 0), waypoint(52, 2)), waypoints);

        CameraController.storeRecordingWaypoint(waypoints, waypoint(102, 3));
        assertEquals(List.of(waypoint(0, 0), waypoint(52, 2), waypoint(102, 3)), waypoints);

        // 最终采样替换相同时间戳的客户端刻采样。
        CameraController.storeRecordingWaypoint(waypoints, waypoint(102, 4));
        assertEquals(List.of(waypoint(0, 0), waypoint(52, 2), waypoint(102, 4)), waypoints);

        assertThrows(
                IllegalArgumentException.class,
                () -> CameraController.storeRecordingWaypoint(waypoints, waypoint(101, 5))
        );
    }

    @Test
    void pausingScreenIsDetectedBeforeMinecraftRefreshesItsCachedPauseFlag() {
        assertTrue(CameraController.isPausedOrWillPause(true, false, false, false, false));
        assertTrue(CameraController.isPausedOrWillPause(false, true, false, true, false));
        assertTrue(CameraController.isPausedOrWillPause(false, true, false, false, true));

        // 多人游戏中的暂停菜单不会暂停世界。
        assertFalse(CameraController.isPausedOrWillPause(false, false, false, true, false));
        assertFalse(CameraController.isPausedOrWillPause(false, true, true, true, false));
    }

    private static CameraPath.Waypoint waypoint(long timeMs, double x) {
        return new CameraPath.Waypoint(timeMs, x, 0, 0, 0, 0, null);
    }
}
