/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.MinecraftRenderAccess;
import com.nvidia.rtxremix.minecraft.ResourceIds;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/** 提取渲染层的纹理、几何类型及材质信息。 */
final class RenderLayerUtils {

    /** 为无纹理的几何层提供稳定的材质标识。 */
    static final ResourceLocation UNTEXTURED_LAYER_ID =
            ResourceIds.fromNamespaceAndPath("rtxremix", "untextured_entity_layer");

    private RenderLayerUtils() {}

    /** 使用弱键缓存可捕获的图层纹理，避免延长临时图层的寿命。 */
    private static final Map<RenderType, Optional<ResourceLocation>> capturableTextureCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** 使用弱键缓存是否需要每帧重建。 */
    private static final Map<RenderType, Boolean> streamedPerFrameCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** 缓存每种渲染层的场景纹理，排除穿墙文字、附魔叠加和无纹理层。 */
    static Optional<ResourceLocation> capturableTexture(RenderType layer) {
        return capturableTextureCache.computeIfAbsent(layer, RenderLayerUtils::capturableTextureUncached);
    }

    private static Optional<ResourceLocation> capturableTextureUncached(RenderType layer) {
        // 原版附魔层靠深度相等测试裁掉透明区域。把整张叠加纹理当作实体会挡住手持物。
        // 基础模型仍由物品层捕获，背包等二维界面仍由原版绘制。
        if (layer == RenderType.glint() || layer == RenderType.glintTranslucent()
                || layer == RenderType.entityGlint()
                || layer == RenderType.armorEntityGlint()) {
            return Optional.empty();
        }
        if (layer instanceof RenderType.CompositeRenderType multiPhase
                && multiPhase.state().depthTestState == RenderStateShard.NO_DEPTH_TEST) {
            return Optional.empty();
        }
        return extractTexture(layer);
    }

    private static Optional<ResourceLocation> extractTexture(RenderType layer) {
        if (layer instanceof RenderType.CompositeRenderType multiPhase) {
            RenderType.CompositeState phases = multiPhase.state();
            // 末地门着色器按屏幕坐标混合两张纹理，原始顶点只有位置，需要单独处理。
            if (phases.shaderState == RenderStateShard.RENDERTYPE_END_PORTAL_SHADER) {
                return EndPortalSurface.PORTAL_TEXTURE;
            }
            if (phases.shaderState == RenderStateShard.RENDERTYPE_END_GATEWAY_SHADER) {
                return EndPortalSurface.GATEWAY_TEXTURE;
            }
            RenderStateShard.EmptyTextureStateShard textureBase = phases.textureState;

            if (textureBase instanceof RenderStateShard.TextureStateShard texture) {
                return texture.cutoutTexture();
            }
        }
        return Optional.empty();
    }

    /** 选择顶点解释方式。无法组成三角形的图元返回空值。 */
    static Optional<EntityTopology> topology(RenderType layer) {
        return switch (layer.mode()) {
            case QUADS -> Optional.of(EntityTopology.QUADS);
            case TRIANGLE_STRIP -> Optional.of(EntityTopology.TRIANGLE_STRIP);
            default -> Optional.empty();
        };
    }

    /** 只允许有顶点颜色的拴绳和文字底板。无深度测试的底板仍按场景深度遮挡。 */
    static boolean isCapturableUntexturedLayer(RenderType layer) {
        return extractTexture(layer).isEmpty()
                && (isNamePlate(layer) || topology(layer).orElse(null) == EntityTopology.TRIANGLE_STRIP)
                && MinecraftRenderAccess.hasColor(layer);
    }

    private static boolean isNamePlate(RenderType layer) {
        return layer == RenderType.textBackground() || layer == RenderType.textBackgroundSeeThrough();
    }


    /** 判断图层顶点每帧是否变化，不稳定的几何体不能跨帧共享网格。 */
    static boolean isStreamedPerFrame(RenderType layer) {
        return streamedPerFrameCache.computeIfAbsent(layer, RenderLayerUtils::isStreamedPerFrameUncached);
    }

    private static boolean isStreamedPerFrameUncached(RenderType layer) {
        boolean beaconBeamProgram = layer instanceof RenderType.CompositeRenderType multiPhase
                && multiPhase.state().shaderState == RenderStateShard.RENDERTYPE_BEACON_BEAM_SHADER;
        return classifyStreamedPerFrame(topology(layer).orElse(EntityTopology.QUADS), beaconBeamProgram);
    }

    static boolean classifyStreamedPerFrame(EntityTopology topology, boolean beaconBeamProgram) {
        return topology == EntityTopology.TRIANGLE_STRIP || beaconBeamProgram;
    }

    /** 根据实际渲染阶段状态选择 Remix 材质。 */
    static EntitySurfaceMode surfaceMode(RenderType layer) {
        if (isNamePlate(layer)) return EntitySurfaceMode.TRANSLUCENT;
        if (!(layer instanceof RenderType.CompositeRenderType multiPhase)) {
            return EntitySurfaceMode.CUTOUT;
        }

        RenderType.CompositeState phases = multiPhase.state();
        // 烘焙后的末地门纹理完全不透明，不需要额外的透明度测试。
        if (phases.shaderState == RenderStateShard.RENDERTYPE_END_PORTAL_SHADER
                || phases.shaderState == RenderStateShard.RENDERTYPE_END_GATEWAY_SHADER) {
            return EntitySurfaceMode.OPAQUE;
        }
        return classifySurfaceMode(
                phases.shaderState == RenderStateShard.RENDERTYPE_EYES_SHADER
                        || phases.shaderState == RenderStateShard.RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER,
                phases.shaderState == RenderStateShard.RENDERTYPE_BEACON_BEAM_SHADER,
                phases.transparencyState == RenderStateShard.ADDITIVE_TRANSPARENCY,
                phases.transparencyState == RenderStateShard.TRANSLUCENT_TRANSPARENCY
                        || phases.transparencyState == RenderStateShard.CRUMBLING_TRANSPARENCY,
                phases.shaderState == RenderStateShard.RENDERTYPE_ENTITY_SOLID_SHADER,
                phases.shaderState == RenderStateShard.RENDERTYPE_TEXT_SHADER
                        || phases.shaderState == RenderStateShard.RENDERTYPE_TEXT_INTENSITY_SHADER);
    }

    /** 原版文字着色器通过混合平滑字形边缘，捕获时需保留字形、地图像素和标记的覆盖关系。 */
    static EntitySurfaceMode classifySurfaceMode(boolean emissiveProgram, boolean beaconBeamProgram,
                                                 boolean additiveTransparency,
                                                 boolean translucentTransparency, boolean solidProgram,
                                                 boolean textProgram) {
        if (beaconBeamProgram) {
            return translucentTransparency
                    ? EntitySurfaceMode.EMISSIVE : EntitySurfaceMode.EMISSIVE_CUTOUT;
        }
        if (emissiveProgram || additiveTransparency) {
            return EntitySurfaceMode.EMISSIVE;
        }
        if (textProgram) {
            return EntitySurfaceMode.CUTOUT;
        }
        if (translucentTransparency) {
            return EntitySurfaceMode.TRANSLUCENT;
        }
        if (solidProgram) {
            return EntitySurfaceMode.OPAQUE;
        }
        return EntitySurfaceMode.CUTOUT;
    }
}
