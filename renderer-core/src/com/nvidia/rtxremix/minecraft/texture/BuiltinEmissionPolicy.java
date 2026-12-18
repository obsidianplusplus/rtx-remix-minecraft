/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

/**
 * 为没有独立解析光源的方块补充表面自发光，使 RTXDI 需要采样的光源列表保持较小。
 * 这类方块完全依靠发光纹素呈现亮度。
 *
 * <p>{@code gain} 缩放资源包在 {@code _s} 透明度通道中提供的自发光。
 * 构建图集和逐帧动画必须采用同一倍率，防止亮度跳变。
 * 仅当资源包未提供自发光时，才按精灵本身的纹理坐标使用内置 {@code mask}。
 */
public final class BuiltinEmissionPolicy {
    /** 灯笼的资源包自发光原本按配合独立光源设计，峰值约 0.39、均值约 0.03。取消独立光源后需补偿亮度。 */
    private static final float LANTERN_GAIN = 2.5f;

    /** 按精灵内部的归一化纹理坐标计算自发光强度，两个坐标都位于左闭右开区间 [0, 1)。 */
    @FunctionalInterface
    public interface Mask {
        float factor(float u, float v);
    }

    /**
     * 原版海泡菜模型用 16×16 纹理绘制嫩芽，纵坐标在 [0, 5)，横坐标在 [1, 3) 或 [13, 15)，
     * 尖端位于第 0 行。仅含水模型有嫩芽，因此干燥海泡菜不会发光，与原版亮度零一致。
     *
     * <p>尖端达到最大发光强度，沿顶部按二次曲线衰减，各行采样系数约为
     * 0.77、0.39、0.14、0.02，之后归零。主体保持暗色，只让少数纹素点亮海底。
     */
    public static final float SEA_PICKLE_TIP_PEAK = 1.0f;
    public static final float SEA_PICKLE_FADE_ROWS = 4.0f;

    public static final Mask SEA_PICKLE = (u, v) -> {
        float col = u * 16f, row = v * 16f;
        boolean sprout = (col >= 1f && col < 3f) || (col >= 13f && col < 15f);
        if (!sprout || row >= SEA_PICKLE_FADE_ROWS) {
            return 0f;
        }
        float fromTip = 1f - row / SEA_PICKLE_FADE_ROWS;
        return SEA_PICKLE_TIP_PEAK * fromTip * fromTip;
    };

    private BuiltinEmissionPolicy() {
    }

    /** 资源包自带自发光强度的倍率；未配置的精灵保持原值。 */
    public static float gain(String spriteId) {
        return "minecraft:block/lantern".equals(spriteId)
                        || "minecraft:block/soul_lantern".equals(spriteId)
                ? LANTERN_GAIN
                : 1.0f;
    }

    /** 当资源包没有提供自发光数据时使用的内置掩码；无需补充时返回空值。 */
    public static Mask mask(String spriteId) {
        return "minecraft:block/sea_pickle".equals(spriteId) ? SEA_PICKLE : null;
    }
}
