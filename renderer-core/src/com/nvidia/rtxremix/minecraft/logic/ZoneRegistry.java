/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 线程安全的活动区域视图。集成服务端的命令方块扫描和客户端命令都可以写入，渲染线程负责查询。 */
public final class ZoneRegistry {
    private final Map<String, ZoneDefinition> zonesByName = new ConcurrentHashMap<>();

    /** 添加或替换同名区域，返回旧值；首次注册时返回空值。 */
    public ZoneDefinition put(ZoneDefinition zone) {
        return zonesByName.put(zone.name(), zone);
    }

    /** 批量写入快照中的区域，不清空其他来源的记录。 */
    public void putAll(Collection<ZoneDefinition> zones) {
        for (ZoneDefinition zone : zones) {
            put(zone);
        }
    }

    public boolean remove(String name) {
        return zonesByName.remove(name) != null;
    }

    public void clear() {
        zonesByName.clear();
    }

    /** 已注册区域的只读实时视图。 */
    public Collection<ZoneDefinition> zones() {
        return Collections.unmodifiableCollection(zonesByName.values());
    }

    /** 计算相机位置对每个通道的空间权重。同一通道的多个区域取最大值，已无区域的通道不出现在结果中。 */
    public Map<String, Float> channelWeights(double x, double y, double z) {
        Map<String, Float> weights = new HashMap<>();
        for (ZoneDefinition zone : zonesByName.values()) {
            float w = zone.weight(x, y, z);
            weights.merge(zone.channel(), w, Math::max);
        }
        return weights;
    }
}
