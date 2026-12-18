/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import java.util.Objects;

/** 记录单次截图所需的位置、视角和场景状态。静态镜头独立于路径点，不参与路径插值。 */
public final class StillShot {
    private final String name;
    private final double x;
    private final double y;
    private final double z;
    private final float yaw;
    private final float pitch;
    private final long timeOfDay;
    private final Weather weather;
    private final boolean rtxEnabled;
    private final boolean proceduralClouds;

    /** 原版的三种天气状态。 */
    public enum Weather {
        CLEAR("clear"),
        RAIN("rain"),
        THUNDER("thunder");

        private final String wireName;

        Weather(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Weather fromWireName(String name) {
            for (Weather weather : values()) {
                if (weather.wireName.equals(name)) {
                    return weather;
                }
            }
            throw new IllegalArgumentException("不支持的天气类型：" + name);
        }

        public static Weather of(boolean raining, boolean thundering) {
            if (thundering) {
                return THUNDER;
            }
            return raining ? RAIN : CLEAR;
        }
    }

    public StillShot(
            String name,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            long timeOfDay,
            Weather weather,
            boolean rtxEnabled,
            boolean proceduralClouds) {
        this.weather = Objects.requireNonNull(weather, "weather");
        // 名称同时用作 PNG 和 JPEG 的文件名，从文件载入的值也必须通过与聊天输入相同的文件名校验。
        if (!CameraNames.isValid(name)) {
            throw new IllegalArgumentException("镜头名不能作为文件名：“" + name + "”。" + CameraNames.RULE);
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("镜头位置必须为有限数值");
        }
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("镜头旋转角度必须为有限数值");
        }
        if (timeOfDay < 0 || timeOfDay >= 24_000L) {
            throw new IllegalArgumentException("镜头的 timeOfDay 必须在一天内，当前值为 " + timeOfDay);
        }
        this.name = name;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.timeOfDay = timeOfDay;
        this.rtxEnabled = rtxEnabled;
        this.proceduralClouds = proceduralClouds;
    }

    public String name() { return name; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public long timeOfDay() { return timeOfDay; }
    public Weather weather() { return weather; }
    public boolean rtxEnabled() { return rtxEnabled; }
    public boolean proceduralClouds() { return proceduralClouds; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof StillShot)) return false;
        StillShot shot = (StillShot) other;
        return Double.compare(x, shot.x) == 0
                && Double.compare(y, shot.y) == 0
                && Double.compare(z, shot.z) == 0
                && Float.compare(yaw, shot.yaw) == 0
                && Float.compare(pitch, shot.pitch) == 0
                && timeOfDay == shot.timeOfDay
                && rtxEnabled == shot.rtxEnabled
                && proceduralClouds == shot.proceduralClouds
                && name.equals(shot.name)
                && weather == shot.weather;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                name, x, y, z, yaw, pitch, timeOfDay, weather, rtxEnabled, proceduralClouds);
    }

    @Override
    public String toString() {
        return "StillShot[name=" + name + ", x=" + x + ", y=" + y + ", z=" + z
                + ", yaw=" + yaw + ", pitch=" + pitch + ", timeOfDay=" + timeOfDay
                + ", weather=" + weather + ", rtxEnabled=" + rtxEnabled
                + ", proceduralClouds=" + proceduralClouds + "]";
    }
}
