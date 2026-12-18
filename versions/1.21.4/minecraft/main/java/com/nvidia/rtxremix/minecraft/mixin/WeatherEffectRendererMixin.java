/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.weather.RemixWeatherRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;

/** 天气网格仍由原版生成，合成时用 Remix 深度遮挡雨雪。 */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherEffectRendererMixin {
    @WrapMethod(method = "render(Lnet/minecraft/world/level/Level;Lnet/minecraft/client/renderer/MultiBufferSource;IFLnet/minecraft/world/phys/Vec3;)V")
    private void rtxremix$captureWeather(Level level, MultiBufferSource source, int ticks,
            float delta, Vec3 position, Operation<Void> original) {
        RemixWeatherRenderer weather = MinecraftRuntime.isRemixWorldRendering()
                ? MinecraftRuntime.renderer().getWeatherRenderer() : null;
        if (weather == null) {
            original.call(level, source, ticks, delta, position);
            return;
        }
        weather.beginCaptureFrame(Minecraft.getInstance().gameRenderer.lightTexture());
        try {
            original.call(level, weather, ticks, delta, position);
        } finally {
            weather.finishLayer();
        }
    }
}
