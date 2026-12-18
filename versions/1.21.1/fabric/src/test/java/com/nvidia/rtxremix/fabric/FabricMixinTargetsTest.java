/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/** 在 Loader 完成转换后逐个加载已配置的目标类，无需窗口或本机渲染器。 */
@Tag("fabric")
class FabricMixinTargetsTest {
    @TestFactory
    Stream<DynamicTest> loadMixinTargets() throws IOException {
        Set<String> targets = new LinkedHashSet<>();
        JsonObject metadata = readJson("fabric.mod.json");
        for (var config : metadata.getAsJsonArray("mixins")) {
            var file = readJson(config.getAsString());
            String pkg = file.get("package").getAsString();
            for (String group : List.of("mixins", "client")) {
                if (!file.has(group)) continue;
                for (var mixin : file.getAsJsonArray(group)) {
                    String path = (pkg + "." + mixin.getAsString()).replace('.', '/') + ".class";
                    ClassNode type = new ClassNode();
                    try (InputStream in = resource(path)) {
                        new ClassReader(in).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                    }
                    var annotation = type.invisibleAnnotations.stream()
                            .filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;"))
                            .findFirst().orElseThrow(() -> new AssertionError(path));
                    for (int i = 0; i < annotation.values.size(); i += 2) {
                        var key = annotation.values.get(i);
                        if (!key.equals("value") && !key.equals("targets")) continue;
                        for (Object target : (List<?>) annotation.values.get(i + 1)) {
                            targets.add(target instanceof Type t ? t.getClassName() : target.toString());
                        }
                    }
                }
            }
        }
        assertFalse(targets.isEmpty());
        return targets.stream().map(name -> dynamicTest(name,
                () -> Class.forName(name, false, getClass().getClassLoader())));
    }

    private JsonObject readJson(String path) throws IOException {
        // 多个模组都有同名元数据文件，必须在当前模组的根目录查找。
        var mod = FabricLoader.getInstance().getModContainer(RtxRemixCommonMod.MOD_ID).orElseThrow();
        try (var reader = Files.newBufferedReader(mod.findPath(path).orElseThrow(), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private InputStream resource(String path) throws IOException {
        InputStream input = getClass().getClassLoader().getResourceAsStream(path);
        if (input == null) throw new IOException("缺少资源 " + path);
        return input;
    }
}
