/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.minecraft.asset.RemixLight;
import com.nvidia.rtxremix.minecraft.light.LightPower;
import org.junit.jupiter.api.Test;

class TerrainLightTest {

    private static TerrainLight torchAtOrigin() {
        TerrainLight torch = new TerrainLight(new RemixLight(null, null));
        torch.place(0f, 0f, 0f, LightPower.torchReference());
        return torch;
    }

    private static TerrainLight farTorch() {
        TerrainLight torch = new TerrainLight(new RemixLight(null, null));
        torch.place(30_000_000.5, 64.5, -30_000_000.5, LightPower.torchReference());
        return torch;
    }

    private static float threshold(int reachBlocks) {
        return TerrainLight.thresholdFor(reachBlocks, LightPower.torchReference());
    }

    @Test
    void aTorchIsDrawnInsideItsReachAndSkippedBeyondIt() {
        float threshold = threshold(48);
        assertTrue(torchAtOrigin().shouldDraw(47, 0, 0, threshold, 1));
        assertFalse(torchAtOrigin().shouldDraw(60, 0, 0, threshold, 1));
    }

    @Test
    void theReachIsMeasuredFromTheExactPositionFarFromTheWorldsZero() {
        float threshold = threshold(48);
        // 距离 47.9 格。这里用 float 表示灯光的 x 坐标时，最小间隔已达 2 格。
        assertTrue(farTorch().shouldDraw(30_000_048.4, 64.5, -30_000_000.5, threshold, 1));
        assertFalse(farTorch().shouldDraw(30_000_049.0, 64.5, -30_000_000.5, threshold, 1));
    }

    @Test
    void hysteresisKeepsADrawnLightUntilItFallsWellBeyondReach() {
        float threshold = threshold(48);
        TerrainLight torch = torchAtOrigin();
        assertTrue(torch.shouldDraw(47, 0, 0, threshold, 1));
        // 55 格超过 48 格，但仍在 1.5 倍权重的带内，48 × sqrt(1.5) 约为 58.8 格。
        assertTrue(torch.shouldDraw(55, 0, 0, threshold, 2));
        assertTrue(torch.drawnInFrame(2));
        assertFalse(torch.shouldDraw(60, 0, 0, threshold, 3));
        assertFalse(torch.drawnInFrame(3));
    }

    @Test
    void aFrameSkippedByTheGatesEndsTheBand() {
        float threshold = threshold(48);
        TerrainLight torch = torchAtOrigin();
        assertTrue(torch.shouldDraw(47, 0, 0, threshold, 1));
        // 第 2 帧已在区段层面剔除该灯光，因此没有继续处理它。
        assertFalse(torch.shouldDraw(55, 0, 0, threshold, 3),
                "re-entry needs the full threshold, not the hysteresis band");
    }

    @Test
    void brighterLightsReachFurther() {
        float threshold = threshold(48);
        TerrainLight lightBlock = new TerrainLight(new RemixLight(null, null));
        // 功率是火把的 3.17 倍，可达距离为 48 × sqrt(3.17)，约 85 格。
        lightBlock.place(0f, 0f, 0f, LightPower.torchReference() * 3.17f);
        assertTrue(lightBlock.shouldDraw(80, 0, 0, threshold, 1));
        assertFalse(lightBlock.shouldDraw(90, 0, 0, threshold, 1));
    }

    @Test
    void aLightAtTheCameraIsWeightedAsIfOneBlockAway() {
        TerrainLight candle = new TerrainLight(new RemixLight(null, null));
        float power = 3.3f;
        candle.place(0f, 0f, 0f, power);
        float weightAtOneBlock = (float) (power / (4.0 * Math.PI));
        // 设置距离下限，保证灯光与相机重合时权重仍然有限。
        // 阈值略高于一格距离的权重时跳过该灯，略低时绘制。
        assertFalse(candle.shouldDraw(0, 0, 0, weightAtOneBlock * 1.01f, 1));
        assertTrue(candle.shouldDraw(0, 0, 0, weightAtOneBlock * 0.99f, 2));
    }
}
