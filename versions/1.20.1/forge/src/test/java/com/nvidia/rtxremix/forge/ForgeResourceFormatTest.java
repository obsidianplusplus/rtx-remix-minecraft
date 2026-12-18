/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.util.LanguageFeatures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 检查 Gradle 合并后的实际资源，避免将 1.21 的资源格式带入 1.20.1。 */
class ForgeResourceFormatTest {
    @Test
    void packagedResourcesTargetMinecraft1201() throws IOException {
        var pack = JsonParser.parseString(readResource("/pack.mcmeta")).getAsJsonObject();
        assertEquals(15, pack.getAsJsonObject("pack").get("pack_format").getAsInt());

        String metadata = readResource("/META-INF/mods.toml");
        assertTrue(metadata.contains("modId=\"rtx_remix_renderer\""));
        assertTrue(metadata.contains("versionRange=\"[1.20.1,1.20.2)\""));
        assertTrue(metadata.contains("loaderVersion=\"[47,)\""));
    }

    @Test
    void copperBeaconUsesPluralDataDirectories() {
        assertDataPath("rtx-remix-renderer/recipe", "copper_beacon.json");
        assertDataPath("rtx-remix-renderer/loot_table", "blocks/copper_beacon.json");
        assertDataPath("minecraft/tags/block", "mineable/pickaxe.json");
        assertDataPath("minecraft/tags/block", "needs_stone_tool.json");
    }

    @Test
    void bundledMixinAcceptsEveryConfigAndItsLanguageFeatures() throws IOException {
        for (String name : List.of(
                "rtx-remix-renderer.mixins.json",
                "rtx-remix-renderer.vanilla-section.mixins.json",
                "rtx-remix-renderer.forge.mixins.json",
                "rtx-remix-renderer.forge-quick-play.mixins.json")) {
            var config = JsonParser.parseString(readResource("/" + name)).getAsJsonObject();
            var level = CompatibilityLevel.valueOf(config.get("compatibilityLevel").getAsString());
            String prefix = "/" + config.get("package").getAsString().replace('.', '/') + "/";
            for (String side : List.of("client", "mixins", "server")) {
                if (!config.has(side)) {
                    continue;
                }
                for (var mixin : config.getAsJsonArray(side)) {
                    String path = prefix + mixin.getAsString().replace('.', '/') + ".class";
                    try (var stream = getClass().getResourceAsStream(path)) {
                        assertNotNull(stream, path);
                        var node = new ClassNode();
                        new ClassReader(stream).accept(node, ClassReader.SKIP_DEBUG);
                        assertTrue(level.supports(LanguageFeatures.scan(node)), path);
                    }
                }
            }
        }
    }

    private void assertDataPath(String base, String file) {
        assertNotNull(getClass().getResource("/data/" + base + "s/" + file));
        assertNull(getClass().getResource("/data/" + base + "/" + file));
    }

    private String readResource(String name) throws IOException {
        try (var input = getClass().getResourceAsStream(name)) {
            assertNotNull(input, name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
