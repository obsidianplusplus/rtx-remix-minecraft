/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

/**
 * 铜信标光束的共享参数。放置的可动灯头、承载方块状态的展示实体和手持物
 * 共用发光面尺寸、柔和度、聚焦和基本锥角。本地手持灯头若受附近障碍物限制，还可扩大锥角。
 *
 * <p>灯塔需要在远处可见，因此辐亮度远高于灯笼，依靠窄光锥限制总功率。
 * 光柱亮度等于辐亮度乘以体积光倍率。三条路径的观看距离差异很大，须各自保留这一对参数，
 * 避免调整其中一种显示时意外改变另一种。
 */
public final class BeaconBeam {

    /** 放置与手持信标共用的美术基准值，扫动的方块展示灯塔保留独立参数。 */
    static final float AUTHORED_INTENSITY_MULTIPLIER = 5.0f;

    /** 放置信标相对于普通方块光源的辐亮度倍率。 */
    static final float INTENSITY_SCALE = 150.0f;

    /** 承载信标方块状态的展示实体所用灯塔光束的辐亮度倍率。 */
    static final float DISPLAY_INTENSITY_SCALE = 15000.0f;

    /** 手持信标的辐亮度倍率，约为放置状态的三分之一。 */
    static final float HELD_INTENSITY_SCALE = 45.0f;

    /**
     * 其他实体手中或第三人称下本地玩家手中的光束所用体积光倍率。
     * 同等辐亮度下取放置状态的四分之一，近处的光束在画面中占比更大。
     * 本地第一人称灯头跟随相机，会导致体积光网格拖影，因此该路径完全关闭体积光。
     */
    static final float HELD_VOLUMETRIC_SCALE = 0.0125f;

    /** 发光面相对手部向前移动的世界距离。世界模型沿视线前移，第一人称沿水平视线移动，避免低头时光源退入会投影的玩家身体。 */
    static final float HELD_LENS_OFFSET = 0.5f;

    /** 与表面的间距超过此值后，本地隐藏玩家模型不再衰减手持光束。定向发光面需要明确的几何间隔。 */
    static final float HELD_SHADOW_CLEARANCE = 0.05f;

    /** 放置信标光束在空气中的可见强度，单独限制强光产生的体积散射。 */
    static final float VOLUMETRIC_SCALE = 0.05f;

    /** 方块展示信标的体积光倍率，可独立于放置状态调节。 */
    static final float DISPLAY_VOLUMETRIC_SCALE = 0.05f;

    /** 圆盘半径取六像素宽镜头的一半。 */
    static final float RADIUS = 3.0f / 16.0f;

    /** 灯头沿安装轴在方块中心上方两像素处转动，镜片位于转轴前方四像素，光源中心再向前一像素以避开镜片表面。 */
    private static final float HEAD_UP_OFFSET = 2.0f / 16.0f;
    private static final float LENS_FACE_OFFSET = 4.0f / 16.0f;
    private static final float LENS_CLEARANCE = 1.0f / 16.0f;
    private static final float LIGHT_FORWARD_OFFSET = LENS_FACE_OFFSET + LENS_CLEARANCE;

    /** 以光轴为基准的半锥角，30 度对应总宽 60 度。运行时将半锥角余弦与光轴、采样方向的点积比较。 */
    public static final float CONE_ANGLE_DEGREES = 30.0f;

    /** 贴墙时发光面被迫靠近相机，手持光束允许扩展到的最大半锥角。 */
    static final float HELD_NEAR_WALL_CONE_ANGLE_DEGREES = 80.0f;

    /** 镜头可用前移距离中用于逐渐扩大近墙锥角的比例。 */
    private static final float HELD_NEAR_WALL_TRANSITION_FRACTION = 0.5f;

    /**
     * 光锥软边宽度以余弦值计。运行时计算
     * {@code smoothstep(cosConeAngle, cosConeAngle + CONE_SOFTNESS, cosTheta)}。
     * 若上限超过 1，连中心也无法达到满强度。例如对窄光锥使用 0.25 的软边宽度，
     * 进一步减小锥角反而会使轴线变暗。
     */
    static final float CONE_SOFTNESS = 0.25f;

    static final float FOCUS_EXPONENT = 2.0f;

    private BeaconBeam() {}

    /** 放置信标应用单个方块倍率前的光束辐亮度系数。 */
    static float intensity(int luminance) {
        return luminance
                * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL
                * INTENSITY_SCALE
                * AUTHORED_INTENSITY_MULTIPLIER;
    }

    /** 方块展示信标的光束辐亮度系数。 */
    static float displayIntensity(int luminance) {
        return luminance
                * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL
                * DISPLAY_INTENSITY_SCALE;
    }

    /** 手持信标的光束辐亮度系数。 */
    static float heldIntensity(int luminance) {
        return luminance
                * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL
                * HELD_INTENSITY_SCALE
                * AUTHORED_INTENSITY_MULTIPLIER;
    }

    static float heldConeAngle(double placementFraction) {
        float blend = (float) Math.max(
                0.0,
                Math.min(
                        1.0,
                        (1.0 - placementFraction)
                                / HELD_NEAR_WALL_TRANSITION_FRACTION));
        blend = blend * blend * (3.0f - 2.0f * blend);
        return CONE_ANGLE_DEGREES
                + (HELD_NEAR_WALL_CONE_ANGLE_DEGREES - CONE_ANGLE_DEGREES) * blend;
    }

    /** 贴墙时扩大光锥，按变化后的立体角近似保持总功率不变。 */
    static float heldConeRadianceScale(float coneAngleDegrees) {
        double baseSolidAngle = 1.0 - Math.cos(Math.toRadians(CONE_ANGLE_DEGREES));
        double widenedSolidAngle = 1.0 - Math.cos(Math.toRadians(coneAngleDegrees));
        return (float) (baseSolidAngle / widenedSolidAngle);
    }

    /** 计算中立姿态下发光中心在指定轴上的局部坐标，方块局部空间为单位立方体。 */
    static float lensLocal(int mountOffset, int facingOffset) {
        return 0.5f
                + HEAD_UP_OFFSET * mountOffset
                + LIGHT_FORWARD_OFFSET * facingOffset;
    }
}
