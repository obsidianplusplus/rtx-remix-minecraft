/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.neoforge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nvidia.rtxremix.minecraft.LoaderArchitectureContract;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 从当前编译目标读取资源，确保没有意外使用 1.21 的元数据或区块编译器。 */
class NeoForgeLoaderResourcesTest {
    private static final String SHARED = "rtx-remix-renderer.mixins.json";
    private static final String TERRAIN = "rtx-remix-renderer.vanilla-section.mixins.json";
    private static final String NEOFORGE = "rtx-remix-renderer.neoforge.mixins.json";
    private static final String METADATA = "META-INF/neoforge.mods.toml";

    @Test
    void metadataRegistersAllThreeMixinConfigs() throws IOException {
        String metadata = resource(METADATA);
        for (String config : List.of(SHARED, TERRAIN, NEOFORGE)) {
            assertTrue(metadata.contains("config=\"" + config + "\""), config);
        }
        assertTrue(metadata.contains("modLoader=\"javafml\""));
        assertTrue(metadata.contains("modId=\"rtx_remix_renderer\""));
        assertFalse(metadata.contains("${"));
        assertFalse(resource("META-INF/accesstransformer.cfg").isBlank());
    }

    @Test
    void sectionAndLoaderMixinsAreClientOnlyAndResolvable() throws IOException {
        assertEquals(Set.of("WorldRendererNeoForgeMixin"), clients(NEOFORGE));
        assertEquals(Set.of("SectionBuilderMixin"), clients(TERRAIN));
    }

    private Set<String> clients(String file) throws IOException {
        JsonObject config = JsonParser.parseString(resource(file)).getAsJsonObject();
        assertTrue(config.get("required").getAsBoolean());
        assertEquals("0.8", config.get("minVersion").getAsString());
        assertEquals("JAVA_21", config.get("compatibilityLevel").getAsString());
        assertEquals(1, config.getAsJsonObject("injectors").get("defaultRequire").getAsInt());
        assertFalse(config.has("refmap"));
        assertFalse(config.has("mixins"));
        assertFalse(config.has("server"));
        String path = "/" + config.get("package").getAsString().replace('.', '/') + "/";
        Set<String> names = new HashSet<>();
        for (var entry : config.getAsJsonArray("client")) {
            String name = entry.getAsString();
            assertTrue(names.add(name), name);
            assertNotNull(getClass().getResource(path + name + ".class"), name);
        }
        return names;
    }

    @Test
    void resourcePackCoversClientResourcesAndServerData() throws IOException {
        JsonObject pack = JsonParser.parseString(resource("pack.mcmeta"))
                .getAsJsonObject().getAsJsonObject("pack");
        assertEquals(32, pack.get("pack_format").getAsInt());
        assertEquals(41, pack.getAsJsonArray("supported_formats").get(1).getAsInt());
    }

    @Test
    void declaredLoaderSuppliesCanonicalServicesAndRuntimeResources() {
        assertTrue(MinecraftPlatform.Services.class.isAssignableFrom(NeoForgePlatformServices.class));
        assertEquals("neoforge", new NeoForgePlatformServices().loaderId());
        assertEquals(METADATA, new NeoForgePlatformServices().metadataResource());
        for (String name : LoaderArchitectureContract.requiredRuntimeResources(METADATA)) {
            assertNotNull(getClass().getClassLoader().getResource(name), name);
        }
    }

    @Test
    void benchmarkMetadataIsExpandedForNeoForge() throws IOException {
        Properties metadata = new Properties();
        try (var input = getClass().getResourceAsStream("/benchmark.properties")) {
            assertNotNull(input);
            metadata.load(input);
        }
        assertFalse(metadata.getProperty("git.commit").contains("${"));
        assertFalse(metadata.getProperty("git.branch").contains("${"));
    }

    private String resource(String name) throws IOException {
        try (var input = getClass().getResourceAsStream("/" + name)) {
            assertNotNull(input, name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
