/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biomes;

/** 读取本版原版群系键，配置目录扫描和逐帧选择共用同一组路径。 */
public final class BiomeProfiles26 {
    private static final Set<String> NAMES = collect();

    private BiomeProfiles26() {}

    public static Set<String> names() {
        return NAMES;
    }

    /** 配置文件名不带命名空间，其他模组的同名群系不能套用原版配置。 */
    public static String path(ResourceKey<?> key) {
        if (key == null || !key.isFor(Registries.BIOME)) return null;
        var id = key.identifier();
        return "minecraft".equals(id.getNamespace()) && NAMES.contains(id.getPath()) ? id.getPath() : null;
    }

    private static Set<String> collect() {
        var names = new HashSet<String>();
        for (var field : Biomes.class.getFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || field.getType() != ResourceKey.class) continue;
            try {
                var key = (ResourceKey<?>) field.get(null);
                if (key.isFor(Registries.BIOME) && "minecraft".equals(key.identifier().getNamespace())) {
                    names.add(key.identifier().getPath());
                }
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException("无法读取原版群系键 " + field.getName(), failure);
            }
        }
        return Set.copyOf(names);
    }
}
