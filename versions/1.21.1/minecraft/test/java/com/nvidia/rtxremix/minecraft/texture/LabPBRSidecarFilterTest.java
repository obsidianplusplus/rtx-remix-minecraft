/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.sources.DirectoryLister;
import net.minecraft.client.renderer.texture.atlas.sources.SingleFile;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LabPBRSidecarFilterTest {

    private static final LabPBRSidecarFilter.DirectorySource BLOCKS =
            new LabPBRSidecarFilter.DirectorySource("block", "");
    private static final LabPBRSidecarFilter.DirectorySource PARTICLES =
            new LabPBRSidecarFilter.DirectorySource("particle", "");

    @Test
    void sidecarsOfAStitchedSpriteAreDroppedAndDiscarded() {
        RecordingOutput atlas = atlasOf(
                "stone", "stone_n", "stone_s",
                "oak_leaves", "oak_leaves_sss");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block",
                "stone", "stone_n", "stone_s",
                "oak_leaves", "oak_leaves_sss"), atlas);

        assertEquals(ids("stone", "oak_leaves"), atlas.sprites());
        assertEquals(ids("stone_n", "stone_s", "oak_leaves_sss"), atlas.discarded);
    }

    /**
     * 粒子图集（{@code source:"particle", prefix:""}）将 {@code flame.png} 和它的 LabPBR 附属纹理
     * 拼接为 {@code flame} 和 {@code flame_s} 两个精灵。附属纹理是有对应文件的拼接精灵，
     * 应当移除，基础图保留。
     */
    @Test
    void aSidecarStitchedByAParticleDirectorySourceIsDropped() {
        RecordingOutput atlas = atlasOf("flame", "flame_s");

        new LabPBRSidecarFilter(List.of(PARTICLES)).run(resourcesWithTextures("particle",
                "flame", "flame_s"), atlas);

        assertEquals(ids("flame"), atlas.sprites());
        assertEquals(ids("flame_s"), atlas.discarded);
    }

    /**
     * 带前缀的目录源先去掉前缀再解析文件，因此能按无前缀名称找到附属纹理并将其移除。
     */
    @Test
    void aSidecarUnderADirectoryPrefixIsDroppedUsingThePrefixedFile() {
        RecordingOutput atlas = atlasOf("particle_flame", "particle_flame_s");

        new LabPBRSidecarFilter(List.of(new LabPBRSidecarFilter.DirectorySource("particle", "particle_")))
                .run(resourcesWithTextures("particle", "flame", "flame_s"), atlas);

        assertEquals(ids("particle_flame"), atlas.sprites());
        assertEquals(ids("particle_flame_s"), atlas.discarded);
    }

    /** 原版附魔字形粒子的名称从 {@code sga_a} 到 {@code sga_z}，没有单独的 {@code sga}。 */
    @Test
    void aSuffixedSpriteWithoutItsBaseStays() {
        RecordingOutput atlas = atlasOf("sga_m", "sga_n", "sga_s", "flame");

        new LabPBRSidecarFilter(List.of(PARTICLES)).run(resourcesWithTextures("particle",
                "sga_m", "sga_n", "sga_s", "flame"), atlas);

        assertEquals(ids("sga_m", "sga_n", "sga_s", "flame"), atlas.sprites());
        assertEquals(Set.of(), atlas.discarded);
    }

    @Test
    void theBaseIsLookedUpInTheSidecarsOwnNamespace() {
        RecordingOutput atlas = new RecordingOutput();
        atlas.add(ResourceIds.withDefaultNamespace("block/stone"));
        atlas.add(ResourceIds.fromNamespaceAndPath("other", "block/stone_n"));

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(new FakeResourceManager(Set.of(
                textureFile("minecraft", "block/stone"),
                textureFile("other", "block/stone_n"))), atlas);

        // 去掉后缀后按 other:block/stone 查询基础图，图集中没有此项。
        // 即使 minecraft:block/stone 以及该精灵自己的纹理文件存在，也应保留该精灵。
        assertEquals(Set.of(ResourceIds.withDefaultNamespace("block/stone"),
                ResourceIds.fromNamespaceAndPath("other", "block/stone_n")), atlas.sprites());
    }

    @Test
    void namesThatOnlyEndInTheSuffixLettersStay() {
        RecordingOutput atlas = atlasOf(
                "furnace_front", "furnace_front_on",
                "gras", "grass",
                "tnt_side", "tnt_sides");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block",
                "furnace_front", "furnace_front_on",
                "gras", "grass",
                "tnt_side", "tnt_sides"), atlas);

        assertEquals(6, atlas.sprites().size());
    }

    @Test
    void aTextureNamedLikeASidecarKeepsItsOwnSidecars() {
        RecordingOutput atlas = atlasOf("pipe_s", "pipe_s_n");

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourcesWithTextures("block", "pipe_s", "pipe_s_n"), atlas);

        assertEquals(ids("pipe_s"), atlas.sprites());
    }

    /**
     * {@code single} 来源把石头别名设为 {@code panel_n}，没有目录源将该名称映射到单独的纹理文件。
     * 因此即便图集中存在 {@code panel}，也要保留此别名。
     */
    @Test
    void aColourAliasEndingInASidecarSuffixWithoutItsOwnTextureFileStays() {
        FakeResourceManager resourceManager = new FakeResourceManager(Set.of(
                textureFile("minecraft", "block/dirt"),
                textureFile("minecraft", "block/stone")));

        RecordingOutput atlas = new RecordingOutput();
        new SingleFile(ResourceIds.withDefaultNamespace("block/dirt"),
                Optional.of(ResourceIds.fromNamespaceAndPath("atlas_repro", "block/panel")))
                .run(resourceManager, atlas);
        new SingleFile(ResourceIds.withDefaultNamespace("block/stone"),
                Optional.of(ResourceIds.fromNamespaceAndPath("atlas_repro", "block/panel_n")))
                .run(resourceManager, atlas);

        new LabPBRSidecarFilter(List.of(BLOCKS)).run(resourceManager, atlas);

        assertEquals(Set.of(
                ResourceIds.fromNamespaceAndPath("atlas_repro", "block/panel"),
                ResourceIds.fromNamespaceAndPath("atlas_repro", "block/panel_n")), atlas.sprites());
        assertEquals(Set.of(), atlas.discarded);
    }

    private static RecordingOutput atlasOf(String... paths) {
        RecordingOutput output = new RecordingOutput();
        for (String path : paths) {
            output.add(ResourceIds.withDefaultNamespace(path));
        }
        return output;
    }

    private static Set<ResourceLocation> ids(String... paths) {
        Set<ResourceLocation> ids = new HashSet<>();
        for (String path : paths) {
            ids.add(ResourceIds.withDefaultNamespace(path));
        }
        return ids;
    }

    /**
     * 为默认命名空间中的每个路径提供 {@code textures/<source>/<path>.png} 的资源管理器，
     * 模拟使用给定文件夹和空前缀的目录源执行图集拼接。
     */
    private static FakeResourceManager resourcesWithTextures(String source, String... paths) {
        Set<ResourceLocation> textureFiles = new HashSet<>();
        for (String path : paths) {
            textureFiles.add(textureFile("minecraft", source + "/" + path));
        }
        return new FakeResourceManager(textureFiles);
    }

    private static ResourceLocation textureFile(String namespace, String path) {
        return ResourceIds.fromNamespaceAndPath(namespace, "textures/" + path + ".png");
    }

    private record FakeResourceManager(Set<ResourceLocation> textureFiles) implements ResourceManager {
        private static final Resource TEXTURE_FILE =
                new Resource(new FakePack(), () -> new ByteArrayInputStream(new byte[0]));

        @Override
        public Set<String> getNamespaces() {
            return Set.of();
        }

        @Override
        public Optional<Resource> getResource(ResourceLocation id) {
            return textureFiles.contains(id) ? Optional.of(TEXTURE_FILE) : Optional.empty();
        }

        @Override
        public List<Resource> getResourceStack(ResourceLocation id) {
            return textureFiles.contains(id) ? List.of(TEXTURE_FILE) : List.of();
        }

        @Override
        public Map<ResourceLocation, Resource> listResources(String startingPath,
                                                             Predicate<ResourceLocation> allowedPathPredicate) {
            return Map.of();
        }

        @Override
        public Map<ResourceLocation, List<Resource>> listResourceStacks(String startingPath,
                                                                        Predicate<ResourceLocation> allowedPathPredicate) {
            return Map.of();
        }

        @Override
        public Stream<PackResources> listPacks() {
            return Stream.empty();
        }
    }

    private record FakePack() implements PackResources {
        @Override
        public IoSupplier<InputStream> getRootResource(String... segments) {
            return null;
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, ResourceLocation id) {
            return null;
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput consumer) {
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return Set.of();
        }

        @Override
        public <T> T getMetadataSection(MetadataSectionSerializer<T> serializer) throws IOException {
            return null;
        }

        @Override
        public PackLocationInfo location() {
            return new PackLocationInfo("test", Component.literal("test"), PackSource.DEFAULT,
                    Optional.<KnownPack>empty());
        }

        @Override
        public void close() {
        }
    }

    /** 模拟图集传给各个来源的精灵列表，记录各来源丢弃的提供器。 */
    private static final class RecordingOutput implements SpriteSource.Output {
        private final Map<ResourceLocation, SpriteSource.SpriteSupplier> suppliers = new LinkedHashMap<>();
        final Set<ResourceLocation> discarded = new HashSet<>();

        void add(ResourceLocation id) {
            add(id, new SpriteSource.SpriteSupplier() {
                @Override
                public SpriteContents apply(SpriteResourceLoader loader) {
                    throw new AssertionError("the filter must not load a sprite");
                }

                @Override
                public void discard() {
                    discarded.add(id);
                }
            });
        }

        Set<ResourceLocation> sprites() {
            return suppliers.keySet();
        }

        @Override
        public void add(ResourceLocation id, SpriteSource.SpriteSupplier supplier) {
            suppliers.put(id, supplier);
        }

        @Override
        public void removeAll(Predicate<ResourceLocation> predicate) {
            Iterator<Map.Entry<ResourceLocation, SpriteSource.SpriteSupplier>> entries = suppliers.entrySet().iterator();
            while (entries.hasNext()) {
                Map.Entry<ResourceLocation, SpriteSource.SpriteSupplier> entry = entries.next();
                if (predicate.test(entry.getKey())) {
                    entry.getValue().discard();
                    entries.remove();
                }
            }
        }
    }
}
