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

/** 从 {@link RenderType} 读取捕获所需的图层状态。借助访问扩展获取纹理、着色器与混合状态，结合绘制模式确定材质、顶点拓扑和网格复用方式。 */
final class RenderLayerUtils {

    /** 无纹理图层共享的材质标识，用于材质索引和网格池。 */
    static final ResourceLocation UNTEXTURED_LAYER_ID =
            ResourceIds.fromNamespaceAndPath("rtxremix", "untextured_entity_layer");

    private RenderLayerUtils() {}

    /** 按渲染层缓存可捕获的纹理，弱键允许不再使用的图层被回收。 */
    private static final Map<RenderType, Optional<ResourceLocation>> capturableTextureCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** 同样使用弱键，缓存图层的顶点是否逐帧更新。 */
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
                || layer == RenderType.entityGlint() || layer == RenderType.entityGlintDirect()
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
            // 末地传送门与折跃门在屏幕空间混合两张纹理，顶点只有位置，改用烘焙纹理。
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

    /** 返回可三角化的顶点拓扑。线条等图元返回空值。 */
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


    /** 拴绳随两端的位置变化，信标光束的纹理坐标随时间滚动，因此每帧提交。普通模型通过实例变换复用网格。 */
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

    /** 将渲染状态映射为 Remix 材质。信标外层为半透明发光，核心为裁切发光，隔着折射玻璃仍能保持实体轮廓。 */
    static EntitySurfaceMode surfaceMode(RenderType layer) {
        if (isNamePlate(layer)) return EntitySurfaceMode.TRANSLUCENT;
        if (!(layer instanceof RenderType.CompositeRenderType multiPhase)) {
            return EntitySurfaceMode.CUTOUT;
        }

        RenderType.CompositeState phases = multiPhase.state();
        // 烘焙的传送门纹理完全不透明，省去透明度采样。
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

    /** 字形和地图图标只需覆盖率裁切，避免整层变成半透明。潜行名牌的低透明度字形在提交部件时单独处理。 */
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
