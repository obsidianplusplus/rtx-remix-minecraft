/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.minecraft.light.BlockLightIntensityControls;
import com.nvidia.rtxremix.minecraft.light.HeldLightPolicy;
import com.nvidia.rtxremix.minecraft.light.HeldLightState;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.RemixRenderer;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.sky.SkyLightRenderer;
import com.nvidia.rtxremix.minecraft.sky.SkyRenderer;
import com.nvidia.rtxremix.minecraft.UnfocusedFramerateLimit;
import com.nvidia.rtxremix.minecraft.entity.RemixEntityPass;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 将 RTX 设置绑定到已初始化的 Remix 渲染器。 */
public final class RtxSettingsFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(RtxSettingsFactory.class);

    /** 原版最大渲染距离。超过此范围后不会再剔除任何内容。 */
    private static final int MAX_DISTANCE_CHUNKS = 32;

    private RtxSettingsFactory() {}

    /**
     * 每个选项都要绑定实时读写方法、定义默认值，并提供名称及提示文本。
     * 默认值必须在选项范围内，否则再次读取时会被存储层拒绝。
     * 日月强度归一化到 1.0，其他光照值沿用原有单位。
     * 新增标签还应在 {@code SettingsRowWidthTest} 中登记最宽的显示值。
     */
    public static RtxSettings build(RemixRenderer renderer) {
        List<RtxSetting<?>> list = new ArrayList<>();

        ChunkManager chunks = renderer.getChunkManager();
        RemixEntityPass entities = renderer.getEntityPass();
        PostProcessingSettings postProcessing = renderer.getPostProcessingSettings();

        // 直接绑定到管理器的渲染距离设置。
        list.add(RtxSetting.ofBool("dist.autoFade", SettingGroup.RENDER_DISTANCE,
                "rtxremix.setting.dist.autoFade", "rtxremix.setting.dist.autoFade.tip",
                renderer.isViewDistanceFadeAuto(), renderer::isViewDistanceFadeAuto,
                renderer::setViewDistanceFadeAuto));

        // 实体和光源都以零表示自动跟随视距，共用同一个滑块末端位置。
        list.add(RtxSetting.ofInt("dist.light", SettingGroup.RENDER_DISTANCE,
                "rtxremix.setting.dist.light", "rtxremix.setting.dist.light.tip",
                0, MAX_DISTANCE_CHUNKS, chunks.getLightCullDistance(),
                chunks::getLightCullDistance, chunks::setLightCullDistance));

        list.add(RtxSetting.ofInt("dist.entity", SettingGroup.RENDER_DISTANCE,
                "rtxremix.setting.dist.entity", "rtxremix.setting.dist.entity.tip",
                0, MAX_DISTANCE_CHUNKS, entities.getEntityCullDistance(),
                entities::getEntityCullDistance, entities::setEntityCullDistance));

        list.add(RtxSetting.ofInt("light.reach", SettingGroup.RENDER_DISTANCE,
                "rtxremix.setting.light.reach", "rtxremix.setting.light.reach.tip",
                ChunkManager.MIN_LIGHT_REACH_BLOCKS, ChunkManager.MAX_LIGHT_REACH_BLOCKS,
                chunks.getLightReach(), chunks::getLightReach, chunks::setLightReach));

        list.add(unfocusedFramerate());

        list.add(RtxSetting.ofBool("sky.enabled", SettingGroup.SKY,
                "rtxremix.setting.sky.enabled", "rtxremix.setting.sky.enabled.tip",
                MinecraftRuntime.isSkyEnabled(), MinecraftRuntime::isSkyEnabled,
                v -> {
                    MinecraftRuntime.setSkyEnabled(v);
                    if (renderer.getSkyRenderer() != null) {
                        renderer.getSkyRenderer().forceRefresh();
                    }
                }));

        list.add(RtxSetting.ofBool("sky.ambient", SettingGroup.SKY,
                "rtxremix.setting.sky.ambient", "rtxremix.setting.sky.ambient.tip",
                SkyRenderer.isSkyAmbientRectEnabled(),
                SkyRenderer::isSkyAmbientRectEnabled,
                v -> {
                    SkyRenderer.setSkyAmbientRectEnabled(v);
                    if (renderer.getSkyRenderer() != null) {
                        renderer.getSkyRenderer().forceRefresh();
                    }
                }));
        list.add(skyFloat(
                renderer,
                "sky.mieScatteringAnisotropy",
                "rtxremix.setting.sky.haloFocus",
                0.0,
                SkyRenderer.MAX_MIE_SCATTERING_ANISOTROPY,
                SkyRenderer::getMieScatteringAnisotropy,
                SkyRenderer::setMieScatteringAnisotropy));
        list.add(skyFloat(
                renderer,
                "sky.minimumCelestialWeatherVisibility",
                "rtxremix.setting.sky.minimumCelestialWeatherVisibility",
                0.0,
                1.0,
                SkyRenderer::getMinimumCelestialWeatherVisibility,
                SkyRenderer::setMinimumCelestialWeatherVisibility));

        list.add(RtxSetting.ofBool("clouds.procedural", SettingGroup.CLOUDS,
                "rtxremix.setting.clouds.procedural",
                "rtxremix.setting.clouds.procedural.tip",
                false,
                renderer.getCloudRenderer()::isProceduralClouds,
                renderer.getCloudRenderer()::setProceduralClouds));
        list.add(floatSetting(
                "clouds.vanillaEdgeSmoothness",
                SettingGroup.CLOUDS,
                "rtxremix.setting.clouds.vanillaEdgeSmoothness",
                0.0,
                1.99,
                renderer.getCloudRenderer()::getVanillaEdgeSmoothness,
                renderer.getCloudRenderer()::setVanillaEdgeSmoothness)
                .deferSliderApply());
        list.add(floatSetting(
                "clouds.size",
                SettingGroup.CLOUDS,
                "rtxremix.setting.clouds.size",
                0.1,
                2.0,
                renderer.getCloudRenderer()::getCloudSize,
                renderer.getCloudRenderer()::setCloudSize)
                .deferSliderApply());
        list.add(floatSetting(
                "clouds.height",
                SettingGroup.CLOUDS,
                "rtxremix.setting.clouds.height",
                -128.0,
                128.0,
                renderer.getCloudRenderer()::getCloudsHeight,
                renderer.getCloudRenderer()::setCloudsHeight));

        list.add(skyFloat(renderer, "sky.sunIntensity", "rtxremix.setting.sky.sunIntensity",
                0.0, 100.0,
                SkyLightRenderer::getSunIntensity, SkyLightRenderer::setSunIntensity));
        list.add(skyFloat(renderer, "sky.moonIntensity", "rtxremix.setting.sky.moonIntensity",
                0.0, 10.0,
                SkyLightRenderer::getMoonIntensity, SkyLightRenderer::setMoonIntensity));
        list.add(skyFloat(renderer, "sky.dayAmbient", "rtxremix.setting.sky.dayAmbient",
                0.0, 5.0,
                SkyRenderer::getDayAmbientBoost, SkyRenderer::setDayAmbientBoost));
        list.add(skyFloat(renderer, "sky.nightAmbient", "rtxremix.setting.sky.nightAmbient",
                0.0, 10.0,
                SkyRenderer::getNightAmbientBoost, SkyRenderer::setNightAmbientBoost));

        for (BlockLightIntensityControls.Control control
                : BlockLightIntensityControls.controls()) {
            list.add(RtxSetting.ofFloat(
                    control.settingId(),
                    SettingGroup.BLOCK_LIGHTS,
                    control.labelKey(),
                    "rtxremix.setting.blockLights.multiplier.tip",
                    0.0,
                    BlockLightIntensityControls.MAX_MULTIPLIER,
                    BlockLightIntensityControls.DEFAULT_MULTIPLIER,
                    control::get,
                    control::set));
        }

        list.add(underwaterFlames());

        BlockTextureManager textures = renderer.getTextureManager();
        list.add(RtxSetting.ofFloat(
                RtxOptionFactory.TERRAIN_EMISSION_MULTIPLIER_ID,
                SettingGroup.MATERIALS,
                "rtxremix.setting.materials.terrainEmission",
                "rtxremix.setting.materials.terrainEmission.tip",
                0.0,
                BlockTextureManager.MAX_TERRAIN_EMISSION_MULTIPLIER,
                BlockTextureManager.DEFAULT_TERRAIN_EMISSION_MULTIPLIER,
                () -> (double) textures.getTerrainEmissionMultiplier(),
                value -> textures.setTerrainEmissionMultiplier(value.floatValue())));
        RemixAPI remix = renderer.getRemixApi();
        remixBool("materials.smoothReliefMaps", SettingGroup.MATERIALS,
                "rtxremix.setting.materials.smoothReliefMaps",
                "rtx.materials.smoothReliefMapFiltering",
                remix::getConfigVariableResolved, remix::setConfigVariable)
                .ifPresent(list::add);

        list.add(floatSetting("post.exposure", SettingGroup.TONEMAPPING,
                "rtxremix.setting.post.exposure", 0.0, 2.0,
                postProcessing::getExposure, postProcessing::setExposure));
        list.add(floatSetting("post.shadows", SettingGroup.TONEMAPPING,
                "rtxremix.setting.post.shadows", -5.0, 5.0,
                postProcessing::getShadowLevel, postProcessing::setShadowLevel));
        list.add(floatSetting("post.highlights", SettingGroup.TONEMAPPING,
                "rtxremix.setting.post.highlights", -5.0, 10.0,
                postProcessing::getHighlightsLevel, postProcessing::setHighlightsLevel));

        list.add(floatSetting("post.lowLightAdaptation", SettingGroup.EYE_ADAPTATION,
                "rtxremix.setting.post.lowLightAdaptation", -5.0, 5.0,
                postProcessing::getLowLightAdaptation, postProcessing::setLowLightAdaptation));
        list.add(floatSetting("post.highLightAdaptation", SettingGroup.EYE_ADAPTATION,
                "rtxremix.setting.post.highLightAdaptation", -5.0, 10.0,
                postProcessing::getHighLightAdaptation, postProcessing::setHighLightAdaptation));

        return new RtxSettings(list);
    }

    static RtxSetting<Integer> unfocusedFramerate() {
        return RtxSetting.ofInt(RtxOptionFactory.UNFOCUSED_FRAMERATE_ID, SettingGroup.FRAMERATE,
                "rtxremix.setting.framerate.unfocused",
                "rtxremix.setting.framerate.unfocused.tip",
                UnfocusedFramerateLimit.MIN, UnfocusedFramerateLimit.UNLIMITED,
                UnfocusedFramerateLimit.DEFAULT,
                UnfocusedFramerateLimit::get, UnfocusedFramerateLimit::set)
                .withStep(UnfocusedFramerateLimit.STEP);
    }

    /**
     * 水下明火使用策略默认值，因为命令 /rtx heldlights underwater 可能已经修改了实时值。
     */
    static RtxSetting<Boolean> underwaterFlames() {
        return RtxSetting.ofBool("heldLights.underwaterFlames", SettingGroup.HELD_LIGHTS,
                "rtxremix.setting.heldLights.underwaterFlames",
                "rtxremix.setting.heldLights.underwaterFlames.tip",
                HeldLightPolicy.DEFAULT_FLAMES_ALLOWED_UNDERWATER,
                HeldLightState::areFlamesAllowedUnderwater,
                HeldLightState::setFlamesAllowedUnderwater);
    }

    /**
     * 将 Remix 在启动时解析的布尔值作为默认值。写入后使用本地值，避免下次解析前读到旧值。
     * 运行时不支持该选项时跳过对应控件。
     */
    static Optional<RtxSetting<Boolean>> remixBool(String id, SettingGroup group, String labelKey,
            String option, Function<String, String> configReader,
            BiConsumer<String, String> configWriter) {
        boolean[] value = new boolean[1];
        try {
            value[0] = Boolean.parseBoolean(configReader.apply(option));
        } catch (RemixException e) {
            LOGGER.warn("Remix option {} is unavailable in this runtime, so the {} setting is hidden",
                    option, id, e);
            return Optional.empty();
        }
        return Optional.of(RtxSetting.ofBool(id, group, labelKey, labelKey + ".tip", value[0],
                () -> value[0],
                v -> {
                    value[0] = v;
                    configWriter.accept(option, Boolean.toString(v));
                }));
    }

    private static RtxSetting<Double> skyFloat(RemixRenderer renderer, String id, String labelKey,
            double min, double max,
            Supplier<Float> getter, Consumer<Float> setter) {
        return RtxSetting.ofFloat(id, SettingGroup.SKY, labelKey, labelKey + ".tip",
                min, max, getter.get(),
                () -> (double) getter.get(),
                v -> {
                    setter.accept(v.floatValue());
                    if (renderer.getSkyRenderer() != null) {
                        renderer.getSkyRenderer().forceRefresh();
                    }
                });
    }

    private static RtxSetting<Double> floatSetting(String id, SettingGroup group, String labelKey,
            double min, double max,
            Supplier<Float> getter, Consumer<Float> setter) {
        return RtxSetting.ofFloat(id, group, labelKey, labelKey + ".tip", min, max, getter.get(),
                () -> (double) getter.get(), v -> setter.accept(v.floatValue()));
    }

}
