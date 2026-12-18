/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/** 渲染质量预设，对应运行时支持的画质档位。 */
public enum QualityPreset {
    LOW(3),
    MEDIUM(2),
    HIGH(1),
    ULTRA(0);

    private static final String REMIX_OPTION = "rtx.graphicsPreset";

    /** 运行时 GraphicsPreset 枚举中的对应值。 */
    private final int remixValue;

    QualityPreset(int remixValue) {
        this.remixValue = remixValue;
    }

    /** 供启动器、基准测试工具及游戏命令使用的稳定名称。 */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 选择指定档位，自动模式由运行时根据设备能力决定具体质量。 */
    public void writeTo(BiConsumer<String, String> setConfigVariable) {
        setConfigVariable.accept(REMIX_OPTION, Integer.toString(remixValue));
    }

    public static Optional<QualityPreset> byId(String id) {
        return Arrays.stream(values()).filter(preset -> preset.id().equals(id)).findFirst();
    }

    /** 按性能开销由低到高排列的所有预设标识。 */
    public static List<String> ids() {
        return Collections.unmodifiableList(
                Arrays.stream(values()).map(QualityPreset::id).collect(Collectors.toList()));
    }
}
