/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

/** 游戏逻辑配置共用的通道命名约定。区域按区域前缀和名称组合通道键，必须与定义解析及配置文件发现规则一致。 */
public final class LogicChannels {
    public static final String UNDERWATER = "mc.underwater";
    public static final String VIEW_DISTANCE = "mc.view_distance";
    public static final String VOLUMETRICS_SETTLING = "mc.volumetrics.settling";
    public static final String WEATHER_RAIN = "mc.weather.rain";
    public static final String WEATHER_THUNDER = "mc.weather.thunder";
    public static final String ZONE_PREFIX = "mc.zone.";
    public static final String BIOME_PREFIX = "mc.biome.";
    public static final String TIME_PREFIX = "mc.time.";
    public static final String TIME_DAWN = TIME_PREFIX + "dawn";
    public static final String TIME_DAY = TIME_PREFIX + "day";
    public static final String TIME_DUSK = TIME_PREFIX + "dusk";
    public static final String TIME_NIGHT = TIME_PREFIX + "night";

    private LogicChannels() {
    }
}
