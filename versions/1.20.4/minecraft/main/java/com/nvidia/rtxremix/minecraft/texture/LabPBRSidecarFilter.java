/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.serialization.Codec;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 在原版图集拼接前剔除法线和高光附图，避免颜色贴图在较低细节级别串色。 */
public final class LabPBRSidecarFilter implements SpriteSource {

    private static final SpriteSourceType TYPE = new SpriteSourceType(Codec.unit(new LabPBRSidecarFilter(List.of())));

    private final List<DirectorySource> directorySources;

    public LabPBRSidecarFilter(List<DirectorySource> directorySources) {
        this.directorySources = List.copyOf(directorySources);
    }

    public record DirectorySource(String source, String prefix) {}

    @Override
    public void run(ResourceManager resourceManager, Output output) {

        Set<ResourceLocation> sprites = new HashSet<>();
        output.removeAll(sprite -> {
            sprites.add(sprite);
            return false;
        });
        output.removeAll(sprite -> isSidecar(sprite, sprites, resourceManager));
    }

    private boolean isSidecar(ResourceLocation sprite, Set<ResourceLocation> atlasSprites,
                              ResourceManager resourceManager) {
        String path = sprite.getPath();
        boolean suffixedBaseInAtlas = false;
        for (String suffix : LabPBRVariants.VARIANT_SUFFIXES) {
            if (path.endsWith(suffix)
                    && atlasSprites.contains(sprite.withPath(path.substring(0, path.length() - suffix.length())))) {
                suffixedBaseInAtlas = true;
                break;
            }
        }
        return suffixedBaseInAtlas && hasBackingTextureFile(sprite, resourceManager);
    }

    private boolean hasBackingTextureFile(ResourceLocation sprite, ResourceManager resourceManager) {
        for (DirectorySource directory : directorySources) {
            String prefix = directory.prefix();
            if (!sprite.getPath().startsWith(prefix)) {
                continue;
            }
            String relative = sprite.getPath().substring(prefix.length());
            ResourceLocation textureId = ResourceIds.fromNamespaceAndPath(
                    sprite.getNamespace(), "textures/" + directory.source() + "/" + relative + ".png");
            if (resourceManager.getResource(textureId).isPresent()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public SpriteSourceType type() {
        return TYPE;
    }
}
