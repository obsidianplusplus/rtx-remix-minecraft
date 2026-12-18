/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.serialization.MapCodec;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 从图集候选中排除 LabPBR 的附属纹理，避免粗略级别的颜色混入邻近精灵。 */
public final class LabPBRSidecarFilter implements SpriteSource {

    /** 此过滤器由代码追加，不通过资源文件反序列化，因此无需登记类型。 */
    private static final SpriteSourceType TYPE = new SpriteSourceType(MapCodec.unit(new LabPBRSidecarFilter(List.of())));

    private final List<DirectorySource> directorySources;

    public LabPBRSidecarFilter(List<DirectorySource> directorySources) {
        this.directorySources = List.copyOf(directorySources);
    }

    /** 根据目录来源的文件夹和前缀定位原始纹理。 */
    public record DirectorySource(String source, String prefix) {}

    @Override
    public void run(ResourceManager resourceManager, Output output) {
        // 精灵输出只向批量移除谓词公开已有标识，在此阶段识别附属纹理。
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
