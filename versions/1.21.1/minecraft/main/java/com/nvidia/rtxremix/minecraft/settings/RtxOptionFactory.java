/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.mojang.serialization.Codec;
import com.nvidia.rtxremix.minecraft.UnfocusedFramerateLimit;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** 将 RTX 设置转换为原版选项列表可用的控件。 */
final class RtxOptionFactory {

    static final String ENTITY_DISTANCE_ID = "dist.entity";
    static final String LIGHT_DISTANCE_ID = "dist.light";
    static final String SUN_INTENSITY_ID = "sky.sunIntensity";
    static final String PROCEDURAL_CLOUDS_ID = "clouds.procedural";
    static final String TERRAIN_EMISSION_MULTIPLIER_ID =
            "materials.terrainEmissionMultiplier";
    static final double SUN_MIN_NONZERO_INTENSITY = 0.01;
    static final double SUN_ZERO_SENTINEL_END = 0.02;
    static final double MULTIPLIER_MIN_NONZERO_VALUE = 0.02;
    static final double MULTIPLIER_ZERO_SENTINEL_END = 0.04;
    /**
     * 距离为零代表自动跟随渲染距离，因此在滑块最右侧用位置 33 表示。
     * 只有控件使用这个位置，持久化和默认值比较始终使用实际数值。
     */
    static final int SENTINEL_SLIDER_VALUE = 33;
    static final String UNFOCUSED_FRAMERATE_ID = "framerate.unfocused";

    private RtxOptionFactory() {}

    @SuppressWarnings("unchecked")
    public static OptionInstance<?> toOption(RtxSetting<?> setting) {
        switch (setting.kind()) {
            case BOOL -> {
                RtxSetting<Boolean> s = (RtxSetting<Boolean>) setting;
                return OptionInstance.createBoolean(
                        setting.labelKey(),
                        v -> tooltip(s, v),
                        buttonValueText(value -> booleanValueText(s.id(), value)),
                        s.get(),
                        s::apply);
            }
            case INT -> {
                RtxSetting<Integer> s = (RtxSetting<Integer>) setting;
                int sentinelSliderValue = sentinelSliderValue(s.id());
                int sliderMin = sentinelSliderValue > 0 ? 1 : (int) s.min() / s.step();
                int sliderMax = sentinelSliderValue > 0 ? sentinelSliderValue : (int) s.max() / s.step();
                var callbacks =
                        sliderApplyPolicy(
                                new OptionInstance.IntRange(
                                        sliderMin, sliderMax, true).xmap(
                                                value -> intValueFromSlider(s, value),
                                                value -> sliderValueFromInt(s, value)),
                                s.applySliderValueImmediately());
                return new OptionInstance<>(
                        setting.labelKey(),
                        v -> tooltip(s, v),
                        (optionText, value) -> optionText.copy()
                                .append(": ").append(intValueText(s.id(), value)),
                        callbacks,
                        s.get(),
                        s::apply);
            }
            case FLOAT -> {
                RtxSetting<Double> s = (RtxSetting<Double>) setting;
                double min = s.min();
                double max = s.max();
                var callbacks =
                        sliderApplyPolicy(
                                OptionInstance.UnitDouble.INSTANCE.xmap(
                                        progress -> floatValueFromSlider(
                                                s.id(), progress, min, max),
                                        value -> sliderValueFromFloat(
                                                s.id(), value, min, max)),
                                s.applySliderValueImmediately());
                return new OptionInstance<>(
                        setting.labelKey(),
                        v -> tooltip(s, v),
                        (optionText, value) -> optionText.copy()
                                .append(": ").append(floatValueText(s.id(), value)),
                        callbacks,
                        s.get(),
                        s::apply);
            }
            default -> throw new IllegalStateException("Unknown kind: " + setting.kind());
        }
    }

    /**
     * 按钮自行拼接标签和数值，只返回数值以免重复。滑块直接显示传入的文字，需要带上标签。
     */
    private static <T> OptionInstance.CaptionBasedToString<T> buttonValueText(
            Function<T, Component> valueText) {
        return (optionText, value) -> valueText.apply(value);
    }

    static <T> OptionInstance.SliderableValueSet<T> sliderApplyPolicy(
            OptionInstance.SliderableValueSet<T> callbacks, boolean applyImmediately) {
        if (applyImmediately) {
            return callbacks;
        }
        return new OptionInstance.SliderableValueSet<>() {
            @Override
            public double toSliderValue(T value) {
                return callbacks.toSliderValue(value);
            }

            @Override
            public T fromSliderValue(double sliderProgress) {
                return callbacks.fromSliderValue(sliderProgress);
            }

            @Override
            public Optional<T> validateValue(T value) {
                return callbacks.validateValue(value);
            }

            @Override
            public Codec<T> codec() {
                return callbacks.codec();
            }

            @Override
            public boolean applyValueImmediately() {
                return false;
            }
        };
    }

    private static <T> Tooltip tooltip(RtxSetting<T> setting, T value) {
        Component defaultValue = switch (setting.kind()) {
            case BOOL -> booleanValueText(
                    setting.id(), (Boolean) setting.defaultValue());
            case INT -> intValueText(setting.id(), (Integer) setting.defaultValue());
            case FLOAT -> floatValueText(
                    setting.id(), (Double) setting.defaultValue());
        };
        Component defaultLine = Component.translatable("rtxremix.settings.tooltip.default", defaultValue);
        if (!setting.isDefaultValue(value)) {
            defaultLine = defaultLine.copy()
                    .append(Component.literal(" "))
                    .append(Component.translatable("rtxremix.settings.tooltip.overridden")
                            .withStyle(ChatFormatting.YELLOW));
        }
        return Tooltip.create(CommonComponents.joinLines(
                Component.translatable(setting.tooltipKey()), defaultLine));
    }

    static int intValueFromSlider(RtxSetting<Integer> setting, int sliderValue) {
        int sentinelSliderValue = sentinelSliderValue(setting.id());
        if (sentinelSliderValue > 0 && sliderValue == sentinelSliderValue) {
            return 0;
        }
        return sliderValue * setting.step();
    }

    static int sliderValueFromInt(RtxSetting<Integer> setting, int value) {
        int sentinelSliderValue = sentinelSliderValue(setting.id());
        if (sentinelSliderValue < 0) {
            return value / setting.step();
        }
        if (value == 0) {
            return sentinelSliderValue;
        }
        return Math.max(1, Math.min(sentinelSliderValue - 1, value));
    }

    static double floatValueFromSlider(
            String settingId, double progress, double min, double max) {
        if (SUN_INTENSITY_ID.equals(settingId)) {
            return exponentialValueFromSlider(
                    progress, max, SUN_MIN_NONZERO_INTENSITY,
                    SUN_ZERO_SENTINEL_END);
        }
        if (TERRAIN_EMISSION_MULTIPLIER_ID.equals(settingId)) {
            return exponentialValueFromSlider(
                    progress, max, MULTIPLIER_MIN_NONZERO_VALUE,
                    MULTIPLIER_ZERO_SENTINEL_END);
        }
        return min + progress * (max - min);
    }

    static double sliderValueFromFloat(
            String settingId, double value, double min, double max) {
        if (SUN_INTENSITY_ID.equals(settingId)) {
            return sliderValueFromExponential(
                    value, max, SUN_MIN_NONZERO_INTENSITY,
                    SUN_ZERO_SENTINEL_END);
        }
        if (TERRAIN_EMISSION_MULTIPLIER_ID.equals(settingId)) {
            return sliderValueFromExponential(
                    value, max, MULTIPLIER_MIN_NONZERO_VALUE,
                    MULTIPLIER_ZERO_SENTINEL_END);
        }
        return (value - min) / (max - min);
    }

    private static double exponentialValueFromSlider(
            double progress, double max, double minNonzero, double zeroSentinelEnd) {
        if (progress < zeroSentinelEnd) {
            return 0.0;
        }
        double logarithmicProgress =
                (progress - zeroSentinelEnd) / (1.0 - zeroSentinelEnd);
        return minNonzero * Math.pow(max / minNonzero, logarithmicProgress);
    }

    private static double sliderValueFromExponential(
            double value, double max, double minNonzero, double zeroSentinelEnd) {
        if (value <= 0.0) {
            return 0.0;
        }
        double clamped = Math.max(minNonzero, Math.min(max, value));
        double logarithmicProgress = Math.log(clamped / minNonzero)
                / Math.log(max / minNonzero);
        return zeroSentinelEnd
                + logarithmicProgress * (1.0 - zeroSentinelEnd);
    }

    private static Component floatValueText(String settingId, double value) {
        String formatted = String.format(Locale.ROOT, "%.2f", value);
        if (!TERRAIN_EMISSION_MULTIPLIER_ID.equals(settingId)) {
            return Component.literal(formatted);
        }
        if (value <= 0.0) {
            return Component.translatable("rtxremix.settings.value.off");
        }
        return Component.translatable("rtxremix.settings.value.multiplier", formatted);
    }

    static Component booleanValueText(String settingId, boolean value) {
        if (PROCEDURAL_CLOUDS_ID.equals(settingId)) {
            return Component.translatable(value
                    ? "rtxremix.settings.value.procedural"
                    : "rtxremix.settings.value.classic");
        }
        return Component.translatable(value
                ? "rtxremix.settings.value.on"
                : "rtxremix.settings.value.off");
    }

    static Component intValueText(String settingId, int value) {
        if (UNFOCUSED_FRAMERATE_ID.equals(settingId)) {
            return value == UnfocusedFramerateLimit.UNLIMITED
                    ? Component.translatable("rtxremix.settings.value.unlimited")
                    : Component.translatable("rtxremix.settings.value.framerate", value);
        }
        if (value == 0 && sentinelSliderValue(settingId) > 0) {
            return Component.translatable("rtxremix.settings.value.auto");
        }
        return Component.literal(Integer.toString(value));
    }

    private static int sentinelSliderValue(String settingId) {
        boolean hasSentinel = ENTITY_DISTANCE_ID.equals(settingId)
                || LIGHT_DISTANCE_ID.equals(settingId);
        return hasSentinel ? SENTINEL_SLIDER_VALUE : -1;
    }
}
