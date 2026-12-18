/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.jar.JarFile;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

/** 使用真实加载器转换所有混入目标。只加载类，不创建游戏窗口、不运行客户端入口。 */
public final class VerifyFabricClient {
    public static void main(String[] args) throws Exception {
        Path mod = Path.of(args[0]).toAbsolutePath();
        System.setProperty("fabric.addMods", mod.toString());
        var knot = new Knot(EnvType.CLIENT);
        ClassLoader client = knot.init(new String[]{"--gameDir", Path.of(".").toAbsolutePath().toString()});
        var targets = new HashSet<String>();
        try (JarFile jar = new JarFile(mod.toFile());
             var reader = new InputStreamReader(jar.getInputStream(jar.getJarEntry("rtx-remix-renderer.mixins.json")),
                     StandardCharsets.UTF_8)) {
            var json = JsonParser.parseReader(reader).getAsJsonObject();
            String pkg = json.get("package").getAsString().replace('.', '/');
            for (var name : json.getAsJsonArray("client")) {
                var node = new ClassNode();
                try (InputStream stream = jar.getInputStream(jar.getJarEntry(pkg + "/" + name.getAsString() + ".class"))) {
                    new ClassReader(stream).accept(node, ClassReader.SKIP_CODE);
                }
                for (var a : node.invisibleAnnotations) {
                    if (!a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) continue;
                    for (int i = 0; i < a.values.size(); i += 2) {
                        if (!(a.values.get(i + 1) instanceof java.util.List<?> types)) continue;
                        for (Object type : types) {
                            targets.add(type instanceof Type t ? t.getClassName() : type.toString());
                        }
                    }
                }
            }
        }
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("rtx-remix-renderer")
                || targets.isEmpty()) throw new IllegalStateException("加载器未发现模组或混入目标");
        for (var target : targets) Class.forName(target, false, client).getDeclaredMethods();
        var atlas = Class.forName("net.minecraft.client.renderer.texture.TextureAtlas", false, client);
        atlas.getDeclaredMethod("rtxremix$sprites");
        System.out.println("已用 Fabric Loader 转换并链接 " + targets.size() + " 个客户端目标类");
    }

    private VerifyFabricClient() {}
}
