/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.texture;

import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.minecraft.asset.RemixTextureStore;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterialStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePurpose;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 普通粒子共用 LabPBR 图集材质，反馈粒子共用只显示自身颜色的材质。
 * 地形粒子仍使用 {@link BlockTextureManager} 中的方块图集材质。
 */
public class ParticleAtlasManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ParticleAtlasManager.class);

    private final RemixAPI api;
    private final ParticleAtlasSource source;

    private final List<RemixTexture> managedTextures = new ArrayList<>();
    private final List<RemixMaterial> managedMaterials = new ArrayList<>();

    private RemixMaterial material;
    private RemixMaterial feedbackMaterial;

    private boolean initialized;
    private boolean initFailed;

    public ParticleAtlasManager(RemixAPI api, ParticleAtlasSource source) {
        this.api = api;
        this.source = source;
    }

    public void initialize() {
        if (initialized || initFailed) return;
        try {
            if (api == null || source == null) return;
            ParticleAtlasData atlas = source.load();
            if (atlas == null) return;

            int atlasW = atlas.width;
            int atlasH = atlas.height;
            if (atlasW == 0 || atlasH == 0) {
                LOGGER.warn("Particle atlas dimensions are zero, deferring init");
                return;
            }

            if (atlas.sprites.isEmpty()) {
                LOGGER.warn("Particle atlas has no sprites, deferring init");
                return;
            }

            byte[] albedoRGBA = atlas.albedoRgba;

            int pixels = atlasW * atlasH;
            byte[] normalAtlas    = new byte[pixels * 4];
            byte[] heightAtlas    = new byte[pixels];
            byte[] roughnessAtlas = new byte[pixels];
            byte[] metallicAtlas  = new byte[pixels];
            byte[] emissiveAtlas  = new byte[pixels * 4];

            Arrays.fill(heightAtlas, (byte) 255);
            Arrays.fill(roughnessAtlas, (byte) 180);
            for (int i = 0; i < pixels; i++) {
                int idx4 = i * 4;
                normalAtlas[idx4]     = (byte) 128;
                normalAtlas[idx4 + 1] = (byte) 128;
                normalAtlas[idx4 + 2] = (byte) 255;
                normalAtlas[idx4 + 3] = (byte) 255;
            }

            boolean hasAnyNormal = false, hasAnyHeight = false, hasAnyEmissive = false;
            source.scanVariants();

            for (ParticleSpriteData sprite : atlas.sprites) {
                int pixX = sprite.x;
                int pixY = sprite.y;
                int pixW = sprite.width;
                int pixH = sprite.height;

                BlockTextureManager.ImageResource nImg =
                        source.loadVariant(sprite.id, "_n");
                BlockTextureManager.ImageResource sImg =
                        source.loadVariant(sprite.id, "_s");
                try {
                    if (nImg != null) {
                        LabPBRConverter.PixelImage nPixels = nImg;
                        LabPBRConverter.blitNormal(normalAtlas, atlasW, nPixels, pixX, pixY, pixW, pixH);
                        LabPBRConverter.blitHeight(heightAtlas, atlasW, nPixels, pixX, pixY, pixW, pixH);
                        LabPBRConverter.applyAO(albedoRGBA, atlasW, nPixels, pixX, pixY, pixW, pixH);
                        hasAnyNormal = true;
                        hasAnyHeight = true;
                    }
                    if (sImg != null) {
                        LabPBRConverter.PixelImage sPixels = sImg;
                        LabPBRConverter.blitRoughness(roughnessAtlas, atlasW, sPixels, pixX, pixY, pixW, pixH);
                        LabPBRConverter.blitMetallic(metallicAtlas, atlasW, sPixels, pixX, pixY, pixW, pixH);
                    }
                    if (sImg != null
                            && LabPBRConverter.hasEmissiveData(sImg)) {
                        LabPBRConverter.blitEmissive(
                                emissiveAtlas, atlasW, albedoRGBA, sImg,
                                pixX, pixY, pixW, pixH, 0);
                        hasAnyEmissive = true;
                    }
                } finally {
                    if (nImg != null) nImg.close();
                    if (sImg != null) sImg.close();
                }
            }

            RemixTexture albedoTex = uploadTexture("particle_atlas_albedo",
                    albedoRGBA, atlasW, atlasH, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);

            RemixTexture normalTex = hasAnyNormal
                    ? uploadTexture("particle_atlas_normal", normalAtlas, atlasW, atlasH,
                            TextureFormat.RGBA8_UNORM, TexturePurpose.NORMAL_DX) : null;
            RemixTexture heightTex = hasAnyHeight
                    ? uploadTexture("particle_atlas_height", heightAtlas, atlasW, atlasH,
                            TextureFormat.R8_UNORM, TexturePurpose.HEIGHTMAP) : null;
            RemixTexture roughnessTex = uploadTexture("particle_atlas_roughness",
                    roughnessAtlas, atlasW, atlasH, TextureFormat.R8_UNORM, TexturePurpose.DATA);
            RemixTexture metallicTex = uploadTexture("particle_atlas_metallic",
                    metallicAtlas, atlasW, atlasH, TextureFormat.R8_UNORM, TexturePurpose.DATA);
            RemixTexture emissiveTex = hasAnyEmissive
                    ? uploadTexture("particle_atlas_emissive", emissiveAtlas, atlasW, atlasH,
                            TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR) : null;

            if (albedoTex == null) {
                LOGGER.error("Failed to upload particle atlas albedo, aborting");
                initFailed = true;
                return;
            }

            material = buildOpaqueMaterial(albedoTex, normalTex, heightTex,
                    roughnessTex, metallicTex, emissiveTex);

            if (material == null) {
                LOGGER.error("Failed to create particle material(s)");
                initFailed = true;
                return;
            }

            // 两种材质共用原图集。额外的遮罩只承载透明度，避免直射光把反馈图案冲白。
            RemixTexture mask = uploadTexture("particle_atlas_feedback_mask",
                    feedbackMask(albedoRGBA), atlasW, atlasH, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
            if (mask != null) {
                feedbackMaterial = registerMaterial(feedbackMaterialInfo(mask.getHandle(), albedoTex.getHandle()));
            }
            initialized = true;
            LOGGER.info("Particle atlas initialized ({}x{}, {} sprites, normal={}, height={}, emissive={})",
                    atlasW, atlasH, atlas.sprites.size(),
                    hasAnyNormal, hasAnyHeight, hasAnyEmissive);

        } catch (Exception e) {
            LOGGER.error("Particle atlas init failed", e);
            initFailed = true;
        }
    }

    private RemixMaterial buildOpaqueMaterial(RemixTexture albedo, RemixTexture normal,
                                              RemixTexture height, RemixTexture roughness,
                                              RemixTexture metallic, RemixTexture emissive) {
        MaterialInfoOpaqueEXT.Builder ob = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(1f)
                .metallicConstant(0f)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                .useDrawCallAlphaState(false)
                .alphaTestType(4)
                .alphaReferenceValue(10);
        if (roughness != null) ob.roughnessTexture(roughness.getHandle());
        if (metallic != null)  ob.metallicTexture(metallic.getHandle());
        if (height != null)    ob.heightTexture(height.getHandle()).displaceIn(0.02f);

        MaterialInfo.Builder mb = MaterialInfo.builder()
                .albedoTexture(albedo.getHandle())
                .filterMode(0);
        if (normal != null)   mb.normalTexture(normal.getHandle());
        if (emissive != null) mb.emissiveTexture(emissive.getHandle()).emissiveIntensity(40.0f);

        return registerMaterial(mb.opaqueExt(ob.build()).build());
    }

    static byte[] feedbackMask(byte[] albedoRgba) {
        byte[] mask = new byte[albedoRgba.length];
        for (int i = 3; i < mask.length; i += 4) {
            mask[i] = albedoRgba[i];
        }
        return mask;
    }

    static MaterialInfo feedbackMaterialInfo(long mask, long color) {
        // 黑色反照率压低场景反射，自发光通道保留精灵原色和顶点色。
        // 使用普通透明混合，避免叠加式发光使亮背景上的图案消失。
        return MaterialInfo.builder()
                .albedoTexture(mask)
                .emissiveTexture(color)
                .emissiveIntensity(1.0f)
                .filterMode(0)
                .opaqueExt(MaterialInfoOpaqueEXT.builder()
                        .albedoConstant(0f, 0f, 0f)
                        .roughnessConstant(1f)
                        .metallicConstant(1f)
                        .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                        .useDrawCallAlphaState(false)
                        .alphaTestType(4)
                        .alphaReferenceValue(10)
                        .build())
                .build();
    }

    public RemixMaterial getMaterial()  { return material; }
    public RemixMaterial getFeedbackMaterial() { return feedbackMaterial; }
    public boolean isInitialized()     { return initialized; }

    private RemixTexture uploadTexture(String name, byte[] data, int w, int h, int fmt, int purpose) {
        ByteBuffer buf = DirectBufferPool.acquire(data.length);
        buf.put(data).flip();
        try {
            RemixTexture tex = new RemixTexture(w, h, fmt, purpose, buf);
            // 缓冲区交由纹理管理，RemixAssetBase 在创建成功或失败后都会释放它。
            RemixTextureStore.get().create(tex);
            managedTextures.add(tex);
            return tex;
        } catch (RemixException e) {
            LOGGER.error("Failed to upload particle texture '{}': {}", name, e.getMessage());
            return null;
        }
    }

    private RemixMaterial registerMaterial(MaterialInfo matInfo) {
        try {
            RemixMaterial mat = new RemixMaterial(matInfo);
            RemixMaterialStore.get().create(mat);
            managedMaterials.add(mat);
            return mat;
        } catch (RemixException e) {
            LOGGER.error("Failed to create particle material: {}", e.getMessage());
            return null;
        }
    }

    public void cleanup() {
        for (RemixMaterial mat : managedMaterials)
            if (!mat.isDeleted()) mat.destroy();
        managedMaterials.clear();

        for (RemixTexture tex : managedTextures)
            if (!tex.isDeleted()) tex.destroy();
        managedTextures.clear();

        material = null;
        feedbackMaterial = null;
        initialized = false;
        initFailed = false;
    }

    public interface ParticleAtlasSource {
        ParticleAtlasData load();

        void scanVariants();

        BlockTextureManager.ImageResource loadVariant(Object spriteId, String suffix);
    }

    public static final class ParticleAtlasData {
        public final int width;
        public final int height;
        public final byte[] albedoRgba;
        public final List<ParticleSpriteData> sprites;

        public ParticleAtlasData(
                int width,
                int height,
                byte[] albedoRgba,
                List<ParticleSpriteData> sprites) {
            this.width = width;
            this.height = height;
            this.albedoRgba = albedoRgba;
            this.sprites = sprites;
        }
    }

    public static final class ParticleSpriteData {
        public final Object id;
        public final int x;
        public final int y;
        public final int width;
        public final int height;

        public ParticleSpriteData(
                Object id,
                int x,
                int y,
                int width,
                int height) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }
}
