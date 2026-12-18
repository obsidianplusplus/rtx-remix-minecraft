/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;

/** 内置方块光源规则对应的亮度倍率。 */
public final class BlockLightIntensityControls {

    public static final double DEFAULT_MULTIPLIER = 1.0;
    public static final double MAX_MULTIPLIER = 50.0;

    private static final List<Control> CONTROLS = List.of(
            control("torch", "rtxremix.setting.blockLights.torch"),
            control("soul_torch", "rtxremix.setting.blockLights.soul_torch"),
            control("wall_torch", "rtxremix.setting.blockLights.wall_torch"),
            control("soul_wall_torch", "rtxremix.setting.blockLights.soul_wall_torch"),
            control("redstone_torch", "rtxremix.setting.blockLights.redstone_torch"),
            control("redstone_wall_torch", "rtxremix.setting.blockLights.redstone_wall_torch"),
            control("small_amethyst_bud", "rtxremix.setting.blockLights.small_amethyst_bud"),
            control("medium_amethyst_bud", "rtxremix.setting.blockLights.medium_amethyst_bud"),
            control("large_amethyst_bud", "rtxremix.setting.blockLights.large_amethyst_bud"),
            control("amethyst_cluster", "rtxremix.setting.blockLights.amethyst_cluster"),
            control("campfire", "rtxremix.setting.blockLights.campfire"),
            control("soul_campfire", "rtxremix.setting.blockLights.soul_campfire"),
            control("conduit", "rtxremix.setting.blockLights.conduit"),
            control("light", "rtxremix.setting.blockLights.light"),
            control("candles", "rtxremix.setting.blockLights.candles"),
            control("candle_cakes", "rtxremix.setting.blockLights.candleCakes"));
    private static final Map<ResourceLocation, Control> BY_RULE_ID = indexByRuleId();

    private BlockLightIntensityControls() {}

    public static List<Control> controls() {
        return CONTROLS;
    }

    /**
     * 仅应用用户指定的倍率。资源包替换内置规则后，默认倍率 1 仍保留资源包设定的亮度。
     */
    public static float apply(ResourceLocation ruleId, float baseIntensity) {
        Control control = BY_RULE_ID.get(ruleId);
        return control == null ? baseIntensity : baseIntensity * (float) control.get();
    }

    static void validateBuiltInRules(Set<ResourceLocation> ruleIds) {
        if (!BY_RULE_ID.keySet().equals(ruleIds)) {
            throw new IllegalStateException(
                    "Block-light controls do not match built-in rules: controls="
                            + BY_RULE_ID.keySet() + ", rules=" + ruleIds);
        }
    }

    private static Control control(String rulePath, String labelKey) {
        return control(
                rulePath,
                BlockLightRuleIds.builtIn(rulePath),
                labelKey);
    }

    private static Control control(
            String rulePath, ResourceLocation ruleId, String labelKey) {
        return new Control(
                "blockLights." + rulePath,
                ruleId,
                labelKey);
    }

    private static Map<ResourceLocation, Control> indexByRuleId() {
        Map<ResourceLocation, Control> controls = new LinkedHashMap<>();
        for (Control control : CONTROLS) {
            if (controls.put(control.ruleId(), control) != null) {
                throw new IllegalStateException("Duplicate block-light rule " + control.ruleId());
            }
        }
        return Map.copyOf(controls);
    }

    public static final class Control {
        private final String settingId;
        private final ResourceLocation ruleId;
        private final String labelKey;
        private volatile double multiplier = DEFAULT_MULTIPLIER;

        private Control(String settingId, ResourceLocation ruleId, String labelKey) {
            this.settingId = settingId;
            this.ruleId = ruleId;
            this.labelKey = labelKey;
        }

        public String settingId() {
            return settingId;
        }

        public ResourceLocation ruleId() {
            return ruleId;
        }

        public String labelKey() {
            return labelKey;
        }

        public double get() {
            return multiplier;
        }

        public void set(double multiplier) {
            if (!Double.isFinite(multiplier)
                    || multiplier < 0.0
                    || multiplier > MAX_MULTIPLIER) {
                throw new IllegalArgumentException("Block-light multiplier out of range");
            }
            this.multiplier = multiplier;
        }
    }
}
