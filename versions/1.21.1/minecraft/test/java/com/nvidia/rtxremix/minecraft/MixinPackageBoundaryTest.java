/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinPackageBoundaryTest {
    private static final String MIXIN_PACKAGE = "com.nvidia.rtxremix.minecraft.mixin";
    private static final List<String> MIXIN_CONFIGS = List.of(
            "rtx-remix-renderer.mixins.json",
            "rtx-remix-renderer.vanilla-section.mixins.json");
    private static final String MIXIN_ANNOTATION_PACKAGE = "org.spongepowered.asm.mixin";
    private static final String MEMBER_PREFIX = "rtxremix$";

    @Test
    void productionMixinPackageContainsOnlyConfiguredMixins() throws Exception {
        Path classesRoot = Path.of(MinecraftRuntime.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        Path mixinDirectory = classesRoot.resolve(MIXIN_PACKAGE.replace('.', '/'));

        Set<String> configured = configuredMixins();

        Set<String> unconfigured = new HashSet<>();
        try (Stream<Path> classes = Files.list(mixinDirectory)) {
            classes.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".class") && !name.contains("$"))
                    .map(name -> name.substring(0, name.length() - ".class".length()))
                    .filter(name -> !configured.contains(name))
                    .forEach(unconfigured::add);
        }

        assertEquals(Set.of(), unconfigured,
                "ordinary runtime classes cannot live in Mixin's reserved package");
    }

    /**
     * 除标为影子或由注入器生成的成员外，Mixin 会把声明的每个成员合入目标类。
     * 未加前缀的名称可能与目标类成员或其他模组的 Mixin 冲突。
     * 前缀用于区分这些名称，因此要用断言检查，不能假定总是存在。
     */
    @Test
    void mixinAddedMembersCarryTheModPrefix() throws Exception {
        Set<String> offenders = new TreeSet<>();
        for (String simpleName : configuredMixins()) {
            Class<?> mixin = Class.forName(
                    MIXIN_PACKAGE + "." + simpleName, false, getClass().getClassLoader());
            for (Member member : declaredMembers(mixin)) {
                if (isMerged(member) && !member.getName().toLowerCase().startsWith(MEMBER_PREFIX)) {
                    offenders.add(simpleName + "." + member.getName());
                }
            }
        }

        assertEquals(Set.of(), offenders,
                "mixin-added members must be prefixed with " + MEMBER_PREFIX);
    }

    private Set<String> configuredMixins() throws Exception {
        Set<String> configured = new HashSet<>();
        for (String configName : MIXIN_CONFIGS) {
            JsonObject config;
            try (var stream = MinecraftRuntime.class.getClassLoader()
                    .getResourceAsStream(configName)) {
                assertNotNull(stream, "missing " + configName);
                config = JsonParser.parseReader(
                        new InputStreamReader(stream, StandardCharsets.UTF_8))
                        .getAsJsonObject();
            }
            addEntries(configured, config.getAsJsonArray("mixins"), configName);
            addEntries(configured, config.getAsJsonArray("client"), configName);
            addEntries(configured, config.getAsJsonArray("server"), configName);
        }
        return configured;
    }

    private static List<Member> declaredMembers(Class<?> mixin) {
        List<Member> members = new ArrayList<>();
        for (Field field : mixin.getDeclaredFields()) members.add(field);
        for (Method method : mixin.getDeclaredMethods()) members.add(method);
        return members;
    }

    /** 若 Mixin 以这里声明的名称将成员复制到目标类，则返回真。 */
    private static boolean isMerged(Member member) {
        if (member.isSynthetic() || Modifier.isAbstract(member.getModifiers())) {
            return false;
        }
        for (Annotation annotation : ((AnnotatedElement) member).getAnnotations()) {
            if (annotation.annotationType().getName().startsWith(MIXIN_ANNOTATION_PACKAGE)) {
                return false;
            }
        }
        return !(member instanceof Method method) || !implementsInterfaceMethod(method);
    }

    /** 成员名来自 Mixin 实现的接口，这些接口自身已有前缀。 */
    private static boolean implementsInterfaceMethod(Method method) {
        for (Class<?> implemented : method.getDeclaringClass().getInterfaces()) {
            try {
                implemented.getMethod(method.getName(), method.getParameterTypes());
                return true;
            } catch (NoSuchMethodException ignored) {
                // 由另一个接口或 Mixin 自身声明。
            }
        }
        return false;
    }

    private static void addEntries(
            Set<String> configured, JsonArray entries, String configName) {
        if (entries == null) return;
        for (JsonElement entry : entries) {
            String name = entry.getAsString();
            assertTrue(configured.add(name),
                    name + " is listed more than once across " + MIXIN_CONFIGS
                            + " (last seen in " + configName + ")");
        }
    }
}
