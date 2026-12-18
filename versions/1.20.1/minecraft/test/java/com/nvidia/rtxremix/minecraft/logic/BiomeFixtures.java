/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.world.level.biome.Biomes;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 1.20.1 初始化注册表时，Forge 47 需要由启动器改写的网络事件类，普通测试进程没有这些改写。
 * 直接读取原版静态初始化器传给 register 的字符串，并在 Fabric 的引导测试中与运行时注册表核对。
 */
final class BiomeFixtures {
    private static final Set<String> NAMES = readNames();

    private BiomeFixtures() {}

    static Set<String> vanillaNames() {
        return NAMES;
    }

    private static Set<String> readNames() {
        var biomes = new ClassNode();
        try (var input = Biomes.class.getResourceAsStream("Biomes.class")) {
            assertNotNull(input);
            new ClassReader(input).accept(biomes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new AssertionError("读取原版生物群系失败", e);
        }
        var initializer = biomes.methods.stream()
                .filter(method -> method.name.equals("<clinit>"))
                .findFirst().orElseThrow();
        Set<String> names = new HashSet<>();
        for (var instruction : initializer.instructions) {
            if (instruction instanceof MethodInsnNode call
                    && call.owner.equals(biomes.name) && call.name.equals("register")
                    && instruction.getPrevious() instanceof LdcInsnNode literal
                    && literal.cst instanceof String name) {
                names.add(name);
            }
        }
        long keyCount = biomes.fields.stream()
                .filter(field -> field.desc.equals("Lnet/minecraft/resources/ResourceKey;"))
                .count();
        assertEquals(keyCount, names.size());
        return Set.copyOf(names);
    }
}
