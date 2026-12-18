/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager;
import com.nvidia.rtxremix.minecraft.texture.LabPBRConverter;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.asset.RemixTextureStore;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshSurface;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterialStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixInstanceStore;
import com.nvidia.rtxremix.minecraft.asset.RemixInstance;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueSubsurfaceEXT;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntComparator;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 将 {@link CapturedEntity} 转换为 RTX Remix API 调用。按对象身份区分实体与方块实体。
 * 每个对象可有多层，例如基础模型、衣服和眼睛。捕获的每个长方体或烘焙物品姿态均为刚体，
 * 局部顶点保存在可复用的网格中，原版支点矩阵用作保留实例的变换。位置由渲染线程换算到当前原点。
 * 原版不对这些顶点做形变，额外蒙皮会增加 CPU 开销，且会干扰实例运动历史的追踪。
 *
 * <p>各缓存以逻辑键查找资源管理器持有的对象。
 * <ul>
 * <li>{@code rigidMeshPool} 按纹理、绘制阶段、外壳层及局部几何查找网格。
 * 长方体使用其身份和精灵图，旗帜等画布还需依次包含每层图案的精灵和染色，
 * 其他形状按顶点哈希匹配。</li>
 * <li>{@code materialCache} 按纹理和绘制阶段的行为复用材质。</li>
 * <li>{@code textureSets} 按纹理标识持有底色和各 LabPBR 通道的纹理。</li>
 * </ul>
 *
 * <p>网格池跨对象和帧共享。相同形状的每次出现各有一个保留实例句柄，用当前网格和刚性变换
 * 更新，停止提交时移除。逐帧生成几何的部件绕过池，临时网格进入共享列表，在最后一个实例
 * 不再引用它之后销毁。
 */
public class RemixEntitySubmitter {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixEntitySubmitter.class);

    /** 相邻外壳层之间的偏移量，单位为方块。 */
    static final float SHELL_OFFSET = 0.0005f;
    /**
     * 每个文字层固定占半个文字像素，与物品的顶点容量无关。字形留白会覆盖相邻字形，
     * 发光文字还会叠加八份描边。沿法线按绘制顺序依次前移，避免光线任意命中共面字形。
     */
    private static final float TEXT_LAYER_STEP = 0.5f;
    private static final float TEXT_QUAD_STEP =
            TEXT_LAYER_STEP / (CapturedEntityGeometry.MAX_VERTICES / 4);
    private static final float POM_DISPLACE_IN = 0.25f;
    private static final float EMISSIVE_INTENSITY = 100.0f;
    private static final float COPPER_BEACON_LENS_EMISSION_SCALE = 100.0f;
    private static final float THIN_SSS_MEASUREMENT_DISTANCE = 0.75f;
    private static final int DEFAULT_CUTOUT_ALPHA_REFERENCE = 1;
    private static final int COVERAGE_ALPHA_REFERENCE = 128;
    private static final EntityTextureKey BANNER_PATTERNS_ATLAS_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/atlas/banner_patterns.png");
    private static final EntityTextureKey SHIELD_PATTERNS_ATLAS_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/atlas/shield_patterns.png");
    private static final EntityTextureKey PARTICLE_ATLAS_ID =
            EntityTextureKey.of("minecraft", "textures/atlas/particles.png");
    private static final EntityTextureKey BEDS_ATLAS_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/atlas/beds.png");
    private static final EntityTextureKey MAP_DECORATIONS_ATLAS_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/atlas/map_decorations.png");
    private static final EntityTextureKey BLOCK_ATLAS_TEXTURE =
            EntityTextureKey.of("minecraft", "textures/atlas/blocks.png");
    private static final EntityTextureKey UNTEXTURED_LAYER_TEXTURE =
            EntityTextureKey.of("rtxremix", "untextured_entity_layer");
    private static final EntityTextureKey END_PORTAL_SURFACE_TEXTURE =
            EntityTextureKey.of("rtxremix", "end_portal_surface");
    private static final EntityTextureKey END_GATEWAY_SURFACE_TEXTURE =
            EntityTextureKey.of("rtxremix", "end_gateway_surface");
    private static final String DYNAMIC_MAP_TEXTURE_PREFIX = "dynamic/map/";
    private static final EntityMaterialKey BEDS_ATLAS_MATERIAL_KEY =
            new EntityMaterialKey(BEDS_ATLAS_TEXTURE, EntitySurfaceMode.OPAQUE);
    static final InstanceInfoBlendEXT VERTEX_COLOR_MODULATE =
            InstanceInfoBlendEXT.textureTimesVertexColor();
    static final InstanceInfoBlendEXT BANNER_PATTERN_BLEND =
            InstanceInfoBlendEXT.textureTimesVertexColorTextureAlphaBlend(1);
    /** 三角带形成首个三角形所需的最少顶点数。 */
    private static final int STRIP_MIN_VERTICES = 3;
    /** 无纹理层使用白色底图，与顶点色相乘后表面颜色完全由顶点决定。 */
    private static final byte[] UNTEXTURED_WHITE_PIXEL = {
            (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
    /** 末地传送门只发光，不反射底色，参见 {@link #createEndPortalTextureSet}。 */
    private static final byte[] END_PORTAL_BLACK_PIXEL = {0, 0, 0, (byte) 0xFF};
    private static final int DEFAULT_MAX_MESH_CACHE_ENTRIES = 8192;
    private static final int MAX_MESH_CACHE_ENTRIES = Math.max(128,
            Integer.getInteger("rtxremix.entity.meshCache.maxEntries", DEFAULT_MAX_MESH_CACHE_ENTRIES));
    private static final Predicate<RetainedEntityPart> PART_REUSABLE =
            part -> !part.instance.isDeletedFast();

    private final RemixAPI api;

    /** 材质缓存的不可变键。显式定义哈希公式，使临时查询键与存储键始终一致。 */
    static final class EntityMaterialKey {
        private final EntityTextureKey textureId;
        private final EntitySurfaceMode surfaceMode;

        EntityMaterialKey(EntityTextureKey textureId, EntitySurfaceMode surfaceMode) {
            this.textureId = textureId;
            this.surfaceMode = surfaceMode;
        }

        EntityTextureKey textureId() {
            return textureId;
        }

        EntitySurfaceMode surfaceMode() {
            return surfaceMode;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof EntityMaterialKey)) return false;
            EntityMaterialKey key = (EntityMaterialKey) other;
            return Objects.equals(textureId, key.textureId)
                    && surfaceMode == key.surfaceMode;
        }

        @Override
        public int hashCode() {
            return hash(textureId, surfaceMode);
        }

        static int hash(EntityTextureKey textureId, EntitySurfaceMode surfaceMode) {
            return 31 * Objects.hashCode(textureId) + Objects.hashCode(surfaceMode);
        }
    }

    /** 稳定渲染时复用可变查询键查找材质。只与缓存中的不可变键比较，不能将查询键存入缓存。 */
    static final class EntityMaterialLookupKey {
        private EntityTextureKey textureId;
        private EntitySurfaceMode surfaceMode;

        EntityMaterialLookupKey set(EntityTextureKey textureId, EntitySurfaceMode surfaceMode) {
            this.textureId = textureId;
            this.surfaceMode = surfaceMode;
            return this;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof EntityMaterialKey)) return false;
            EntityMaterialKey e = (EntityMaterialKey) o;
            return Objects.equals(textureId, e.textureId())
                    && surfaceMode == e.surfaceMode();
        }

        @Override
        public int hashCode() {
            return EntityMaterialKey.hash(textureId, surfaceMode);
        }
    }

    interface RigidMeshKey {
        EntityTextureKey texId();
    }

    /** 按捕获顶点的哈希标识几何。拓扑不同的条带与四边形不能共享网格；材质也已写入网格，因此必须区分逐部件确定的表面类型。 */
    static final class HashedMeshKey implements RigidMeshKey {
        private final EntityTextureKey texId;
        private final EntitySurfaceMode surfaceMode;
        private final EntityTopology topology;
        private final int shellLayer;
        private final int vertexCount;
        private final long geometryHash;

        HashedMeshKey(
                EntityTextureKey texId,
                EntitySurfaceMode surfaceMode,
                EntityTopology topology,
                int shellLayer,
                int vertexCount,
                long geometryHash) {
            this.texId = texId;
            this.surfaceMode = surfaceMode;
            this.topology = topology;
            this.shellLayer = shellLayer;
            this.vertexCount = vertexCount;
            this.geometryHash = geometryHash;
        }

        @Override public EntityTextureKey texId() { return texId; }
        EntitySurfaceMode surfaceMode() { return surfaceMode; }
        EntityTopology topology() { return topology; }
        int shellLayer() { return shellLayer; }
        int vertexCount() { return vertexCount; }
        long geometryHash() { return geometryHash; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof HashedMeshKey)) return false;
            HashedMeshKey key = (HashedMeshKey) other;
            return Objects.equals(texId, key.texId)
                    && surfaceMode == key.surfaceMode
                    && topology == key.topology
                    && shellLayer == key.shellLayer
                    && vertexCount == key.vertexCount
                    && geometryHash == key.geometryHash;
        }

        @Override
        public int hashCode() {
            return RigidMeshLookupKey.hashedHash(
                    texId, surfaceMode, topology, shellLayer, vertexCount, geometryHash);
        }
    }

    /**
     * 以烘焙时的长方体面数组和绘制时的精灵图标识网格。{@code sides} 可达的数据仅在烘焙时写入，
     * 因此同一数组引用对应固定的位置、法线和纹理坐标。比较和散列均须按对象身份进行。
     * 模型重载会产生新的面数组，按内容比较可能使新模型继续命中旧网格。
     *
     * <p>网格烘焙了精灵的纹理矩形。箱子变体、各色床、陶片或旗面可共用一个长方体，
     * 因此 {@code sprite} 也按身份区分。未使用精灵时该字段为空。图集重新拼接时会生成新精灵，
     * {@code invalidateMaterialTexture} 会让依赖旧图集的网格失效。
     *
     * <p>同一帧内，{@code texId} 区分共用模型的不同盔甲，{@code surfaceMode} 随玩家皮肤变化，
     * {@code shellLayer} 决定烘焙到顶点的外壳偏移，避免染色皮革的外层与主体重合。
     * 染色通过实例纹理因子传递，刻意从键中省略。彩虹羊、监守者渐隐或淋湿的狼都能复用同一个
     * 白色网格，只更新实例颜色，无需逐帧为每个部件新建原生网格。
     */
    static final class CuboidMeshKey implements RigidMeshKey {
        private final EntityTextureKey texId;
        private final EntitySurfaceMode surfaceMode;
        private final int shellLayer;
        private final Object sides;
        private final Object sprite;

        CuboidMeshKey(
                EntityTextureKey texId,
                EntitySurfaceMode surfaceMode,
                int shellLayer,
                Object sides,
                Object sprite) {
            this.texId = texId;
            this.surfaceMode = surfaceMode;
            this.shellLayer = shellLayer;
            this.sides = sides;
            this.sprite = sprite;
        }

        @Override public EntityTextureKey texId() { return texId; }
        EntitySurfaceMode surfaceMode() { return surfaceMode; }
        int shellLayer() { return shellLayer; }
        Object sides() { return sides; }
        Object sprite() { return sprite; }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof CuboidMeshKey)) return false;
            CuboidMeshKey key = (CuboidMeshKey) other;
            return Objects.equals(texId, key.texId)
                    && surfaceMode == key.surfaceMode
                    && shellLayer == key.shellLayer
                    && sides == key.sides
                    && sprite == key.sprite;
        }

        @Override
        public int hashCode() {
            return RigidMeshLookupKey.cuboidHash(texId, surfaceMode, shellLayer, sides, sprite);
        }
    }

    /**
     * 将单个旗面或盾面上的所有图案按绘制顺序合并为一个网格。运行时按图元索引排列光线经过的
     * 共面贴花，多个单独的长方体网格具有相同索引，混合次序会随遍历顺序改变。
     * 以 {@code shellLayer} 为基础深度，第 k 层位于其外侧 k + 1 层。
     * {@code sides} 和每层的精灵图按身份比较，染色烘焙成顶点色，按值比较。
     */
    static final class CanvasMeshKey implements RigidMeshKey {
        private final EntityTextureKey texId;
        private final EntitySurfaceMode surfaceMode;
        private final int shellLayer;
        private final Object sides;
        private final Object[] sprites;
        private final int[] tints;

        CanvasMeshKey(
                EntityTextureKey texId,
                EntitySurfaceMode surfaceMode,
                int shellLayer,
                Object sides,
                Object[] sprites,
                int[] tints) {
            this.texId = texId;
            this.surfaceMode = surfaceMode;
            this.shellLayer = shellLayer;
            this.sides = sides;
            this.sprites = sprites;
            this.tints = tints;
        }

        @Override public EntityTextureKey texId() { return texId; }
        EntitySurfaceMode surfaceMode() { return surfaceMode; }
        int shellLayer() { return shellLayer; }
        Object sides() { return sides; }
        Object[] sprites() { return sprites; }
        int[] tints() { return tints; }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof CanvasMeshKey)) return false;
            CanvasMeshKey key = (CanvasMeshKey) other;
            if (!Objects.equals(texId, key.texId)
                    || surfaceMode != key.surfaceMode
                    || shellLayer != key.shellLayer
                    || sides != key.sides
                    || sprites.length != key.sprites.length
                    || !Arrays.equals(tints, key.tints)) {
                return false;
            }
            for (int i = 0; i < sprites.length; i++) {
                if (sprites[i] != key.sprites[i]) return false;
            }
            return true;
        }

        @Override
        public int hashCode() {
            int result = RigidMeshLookupKey.canvasHashPrefix(texId, surfaceMode, shellLayer, sides);
            for (int i = 0; i < sprites.length; i++) {
                result = RigidMeshLookupKey.foldCanvasLayer(result, sprites[i], tints[i]);
            }
            return result;
        }
    }

    /** 复用查询键检查刚性网格池。池中只能保存不可变记录，不能存放会被下一次查询改写的临时键。 */
    static final class RigidMeshLookupKey implements RigidMeshKey {
        private EntityTextureKey texId;
        private EntitySurfaceMode surfaceMode;
        private int shellLayer;
        private EntityTopology topology;
        private int vertexCount;
        private long geometryHash;
        private Object sides;
        private Object sprite;
        private int layerHashPrefix;
        private int hashCode;

        private enum Form { CUBOID, HASHED, CANVAS }

        private Form form;
        /** 画布查询直接从捕获的部件中读取每层的精灵与颜色。 */
        private CapturedEntityGeometry canvasSource;
        private int canvasFirstPart;
        private int canvasPatternCount;

        void setLayer(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                      int shellLayer) {
            this.texId = texId;
            this.surfaceMode = surfaceMode;
            this.shellLayer = shellLayer;
            this.layerHashPrefix = layerHash(texId, surfaceMode, shellLayer);
        }

        void setCuboid(Object sides, Object sprite) {
            this.form = Form.CUBOID;
            this.sides = sides;
            this.sprite = sprite;
            this.vertexCount = 0;
            this.geometryHash = 0L;
            this.hashCode = cuboidHash(layerHashPrefix, sides, sprite);
        }

        void setHashed(EntityTopology topology, int vertexCount, long geometryHash) {
            this.form = Form.HASHED;
            this.topology = topology;
            this.vertexCount = vertexCount;
            this.geometryHash = geometryHash;
            this.sides = null;
            this.sprite = null;
            this.hashCode = hashedHash(layerHashPrefix, topology, vertexCount, geometryHash);
        }

        /** 用从 firstPart 开始连续 patternCount 个部件描述同一画布的图案栈。 */
        void setCanvas(Object sides, CapturedEntityGeometry source,
                       int firstPart, int patternCount) {
            this.form = Form.CANVAS;
            this.sides = sides;
            this.sprite = null;
            this.vertexCount = 0;
            this.geometryHash = 0L;
            this.canvasSource = source;
            this.canvasFirstPart = firstPart;
            this.canvasPatternCount = patternCount;
            int result = canvasHashPrefix(layerHashPrefix, sides);
            for (int i = 0; i < patternCount; i++) {
                int part = firstPart + i;
                result = foldCanvasLayer(result, source.getPartSprite(part), source.getPartTint(part));
            }
            this.hashCode = result;
        }

        RigidMeshKey immutableCopy() {
            switch (form) {
                case CUBOID:
                    return new CuboidMeshKey(
                            texId, surfaceMode, shellLayer, sides, sprite);
                case HASHED:
                    return new HashedMeshKey(
                            texId, surfaceMode, topology, shellLayer,
                            vertexCount, geometryHash);
                case CANVAS:
                    Object[] sprites = new Object[canvasPatternCount];
                    int[] tints = new int[canvasPatternCount];
                    for (int i = 0; i < canvasPatternCount; i++) {
                        int part = canvasFirstPart + i;
                        sprites[i] = canvasSource.getPartSprite(part);
                        tints[i] = canvasSource.getPartTint(part);
                    }
                    return new CanvasMeshKey(
                            texId, surfaceMode, shellLayer, sides, sprites, tints);
                default:
                    throw new IllegalStateException("Unknown rigid mesh key form");
            }
        }

        @Override
        public EntityTextureKey texId() {
            return texId;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        @Override
        public boolean equals(Object other) {
            switch (form) {
                case CUBOID:
                    if (!(other instanceof CuboidMeshKey)) return false;
                    CuboidMeshKey cuboid = (CuboidMeshKey) other;
                    return Objects.equals(texId, cuboid.texId())
                        && surfaceMode == cuboid.surfaceMode()
                        && shellLayer == cuboid.shellLayer()
                        && sides == cuboid.sides()
                        && sprite == cuboid.sprite();
                case HASHED:
                    if (!(other instanceof HashedMeshKey)) return false;
                    HashedMeshKey hashed = (HashedMeshKey) other;
                    return Objects.equals(texId, hashed.texId())
                        && surfaceMode == hashed.surfaceMode()
                        && topology == hashed.topology()
                        && shellLayer == hashed.shellLayer()
                        && vertexCount == hashed.vertexCount()
                        && geometryHash == hashed.geometryHash();
                case CANVAS:
                    return other instanceof CanvasMeshKey
                            && equalsCanvas((CanvasMeshKey) other);
                default:
                    return false;
            }
        }

        private boolean equalsCanvas(CanvasMeshKey key) {
            if (!Objects.equals(texId, key.texId())
                    || surfaceMode != key.surfaceMode()
                    || shellLayer != key.shellLayer()
                    || sides != key.sides()
                    || canvasPatternCount != key.sprites().length) {
                return false;
            }
            for (int i = 0; i < canvasPatternCount; i++) {
                int part = canvasFirstPart + i;
                if (canvasSource.getPartSprite(part) != key.sprites()[i]
                        || canvasSource.getPartTint(part) != key.tints()[i]) {
                    return false;
                }
            }
            return true;
        }

        static int cuboidHash(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                              int shellLayer, Object sides, Object sprite) {
            return cuboidHash(layerHash(texId, surfaceMode, shellLayer), sides, sprite);
        }

        private static int cuboidHash(int layerHashPrefix, Object sides, Object sprite) {
            int result = 31 * layerHashPrefix + System.identityHashCode(sides);
            return 31 * result + System.identityHashCode(sprite);
        }

        static int hashedHash(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                              EntityTopology topology, int shellLayer,
                              int vertexCount, long geometryHash) {
            return hashedHash(layerHash(texId, surfaceMode, shellLayer),
                    topology, vertexCount, geometryHash);
        }

        private static int hashedHash(int layerHashPrefix, EntityTopology topology,
                                      int vertexCount, long geometryHash) {
            int result = 31 * layerHashPrefix + topology.ordinal();
            result = 31 * result + vertexCount;
            return 31 * result + Long.hashCode(geometryHash);
        }

        static int canvasHashPrefix(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                                    int shellLayer, Object sides) {
            return canvasHashPrefix(layerHash(texId, surfaceMode, shellLayer), sides);
        }

        private static int canvasHashPrefix(int layerHashPrefix, Object sides) {
            return 31 * layerHashPrefix + System.identityHashCode(sides);
        }

        /** 将单层精灵的对象身份和染色值合并到累积哈希。 */
        static int foldCanvasLayer(int result, Object sprite, int tint) {
            return 31 * (31 * result + System.identityHashCode(sprite)) + tint;
        }

        private static int layerHash(EntityTextureKey texId,
                                     EntitySurfaceMode surfaceMode,
                                     int shellLayer) {
            int result = Objects.hashCode(texId);
            result = 31 * result + Objects.hashCode(surfaceMode);
            return 31 * result + shellLayer;
        }
    }

    private static final class RetainedEntityPart {
        final RemixInstance instance;
        final Transform transform = new Transform();
        RigidMeshKey meshKey;

        RetainedEntityPart(RemixInstance instance, RigidMeshKey meshKey) {
            this.instance = instance;
            this.meshKey = meshKey;
        }
    }

    /** 缓存条目记录网格和最近使用的帧，淘汰时跳过当帧引用的条目。 */
    private static final class PooledMesh {
        final RemixMesh mesh;
        long lastUsedFrame;

        PooledMesh(RemixMesh mesh, long lastUsedFrame) {
            this.mesh = mesh;
            this.lastUsedFrame = lastUsedFrame;
        }
    }

    /** 跨帧、跨实体共享局部坐标刚性网格。按访问顺序保存以便优先淘汰最久未使用的条目，命中时仅调整链表指针。 */
    private final LinkedHashMap<RigidMeshKey, PooledMesh> rigidMeshPool =
            new LinkedHashMap<>(256, 0.75f, true);
    /** 保留本帧及上一帧的流式网格，等引用旧网格的实例全部更新或退役后再释放。 */
    private List<RemixMesh> transientMeshes = new ArrayList<>();
    private List<RemixMesh> previousTransientMeshes = new ArrayList<>();
    /** 按所有者身份和部件槽位记录场景中的活动实例，其生命周期与所引用的共享网格分开管理。 */
    private final RetainedEntityPartRegistry<Object, RetainedEntityPart> retainedEntityParts =
            new RetainedEntityPartRegistry<>();
    /** 当前是否已开启捕获窗口，参见 {@link #beginFrame()}。 */
    private boolean frameOpen = false;
    private RemixMesh pendingPartMesh;
    private RigidMeshKey pendingPartKey;
    private final Supplier<RetainedEntityPart> PENDING_PART_FACTORY = this::createPendingRetainedPart;
    private final EntityMaterialLookupKey materialLookupKey = new EntityMaterialLookupKey();
    private final Map<EntityMaterialKey, RemixMaterial> materialCache = new HashMap<>();
    /** 放置后的信标镜头材质可独立变化，因此它的单表面网格不能加入全局刚性网格池。 */
    private final IdentityHashMap<Object, BeaconLensAssets>
            beaconLensAssets = new IdentityHashMap<>();
    /** 首次绘制熄灭的手持物时再获取无自发光图集材质。 */
    private RemixMaterial dousedAtlasMaterial;
    private final Map<EntityTextureKey, EntityTextureSet> textureSets = new HashMap<>();
    private final Map<EntityTextureKey, TextureSize> dynamicTextureSizes = new HashMap<>();
    private final Map<EntityTextureKey, Long> dynamicTextureVersions = new HashMap<>();
    private final Set<EntityTextureKey> failedTextures = new HashSet<>();
    /** 只记录资源包查找失败，不能把整个纹理集永久判为不存在。下载的皮肤可能稍后通过动态缓存到达，资源重载时会清空此记录。 */
    private final Set<EntityTextureKey> resourceMissing = new HashSet<>();

    // 缺少材质的图层不会进入场景。启动时图集和异步皮肤尚未就绪属正常情况，只报告持续缺失的材质键。
    private static final long MISSING_MATERIAL_WARN_FRAMES = 600;
    private final Map<EntityMaterialKey, Long> missingMaterialSince = new HashMap<>();
    private final Set<EntityMaterialKey> warnedMissingMaterials = new HashSet<>();

    private static RemixEntitySubmitter activeSubmitter;

    private final ParticleAtlasManager particleAtlasManager;
    private final EntityTextureSource textureSource;
    private final EntitySubmissionAdapter submissionAdapter;
    private final RenderOrigin renderOrigin;

    private static final class EntityTextureSet {
        RemixTexture albedo;
        RemixTexture normal;
        RemixTexture height;
        RemixTexture roughness;
        RemixTexture metallic;
        RemixTexture emissive;
        RemixTexture sssThickness;
        RemixTexture sssAlbedo;
        float emissiveIntensity = EMISSIVE_INTENSITY;
        /** 没有 LabPBR 数据时使用的默认粗糙度。 */
        float roughnessConstant = 0.7f;
        /** 没有 LabPBR 数据时使用的默认金属度。 */
        float metallicConstant = 0f;
        boolean hasPBR;
        final List<RemixTexture> ownedTextures = new ArrayList<>();

        void own(RemixTexture texture) {
            if (texture != null) ownedTextures.add(texture);
        }

        void destroy() {
            for (RemixTexture texture : ownedTextures) {
                if (texture != null && !texture.isDeleted()) texture.destroy();
            }
            ownedTextures.clear();
        }
    }

    private static final class BeaconLensAssets {
        final RemixMaterial material;
        final RemixMesh mesh;
        final Object sides;
        final Object sprite;
        float intensityMultiplier;
        long lastSeenFrame;

        BeaconLensAssets(
                RemixMaterial material,
                RemixMesh mesh,
                Object sides,
                Object sprite,
                float intensityMultiplier,
                long lastSeenFrame) {
            this.material = material;
            this.mesh = mesh;
            this.sides = sides;
            this.sprite = sprite;
            this.intensityMultiplier = intensityMultiplier;
            this.lastSeenFrame = lastSeenFrame;
        }
    }

    private int lastDrawCount;
    private int lastMeshCreateCount;
    /** 与保留部件共享帧序号，时钟由注册表持有。 */
    private long frameIndex() {
        return retainedEntityParts.frameIndex();
    }

    // 复用变换对象，避免逐帧逐部件分配。
    private final Transform reusableWorldTransform = new Transform();
    private final Transform reusableRigidTransform = new Transform();

    // 长方体部件不捕获顶点。未命中缓存时，从烘焙后不可变的模型长方体重建几何。
    private final CapturedEntityGeometry rebuildScratch;

    /** 手持火焰借用粒子图集管理器的材质；渲染原点用于把绝对世界坐标换算成场景坐标。 */
    public RemixEntitySubmitter(
            RemixAPI api,
            ParticleAtlasManager particleAtlasManager,
            EntityTextureSource textureSource,
            EntitySubmissionAdapter submissionAdapter,
            RenderOrigin renderOrigin) {
        this.api = api;
        this.particleAtlasManager = particleAtlasManager;
        this.textureSource = Objects.requireNonNull(textureSource, "textureSource");
        this.submissionAdapter =
                Objects.requireNonNull(submissionAdapter, "submissionAdapter");
        this.renderOrigin = Objects.requireNonNull(renderOrigin, "renderOrigin");
        this.rebuildScratch = submissionAdapter.createGeometryScratch();
        activeSubmitter = this;
    }

    public int getLastDrawCount() { return lastDrawCount; }
    public int getLastMeshCreateCount() { return lastMeshCreateCount; }
    /** 统计仍保留的刚性网格，用于观察按身份复用的效果。 */
    public int getPoolSize() { return rigidMeshPool.size(); }

    /** 开启帧捕获。原版世界绘制开始和后续批量提交都可能调用此方法，因此重复调用不得重置当前帧。 */
    public void beginFrame() {
        if (frameOpen) {
            return;
        }
        frameOpen = true;
        retainedEntityParts.beginFrame();
        lastDrawCount = 0;
        lastMeshCreateCount = 0;
    }

    /** 先退役本帧未出现的实例，再销毁不再被引用的临时网格，最后修剪长期未使用的池化网格。 */
    public void endFrame() {
        if (!frameOpen) {
            return;
        }
        // 即使原生销毁失败，也必须结束当前帧，避免后续帧误以为捕获窗口仍然处于开启状态。
        try {
            retainedEntityParts.endFrame(RemixEntitySubmitter::destroyRetainedPart);
            retireUnseenBeaconLensAssets();
            retireTransientMeshes();
            evictColdRigidMeshesIfNeeded();
        } finally {
            frameOpen = false;
        }
    }

    /** 当帧更新和退役扫描结束后，旧实例不再引用上一帧的临时网格，此时才能销毁上一帧网格并保留本帧网格。 */
    private void retireTransientMeshes() {
        destroyMeshes(previousTransientMeshes);
        List<RemixMesh> emptied = previousTransientMeshes;
        previousTransientMeshes = transientMeshes;
        transientMeshes = emptied;
    }

    private static void destroyMeshes(List<RemixMesh> meshes) {
        for (RemixMesh mesh : meshes) {
            if (!mesh.isDeletedFast()) mesh.destroy();
        }
        meshes.clear();
    }

    private static void destroyRetainedPart(RetainedEntityPart part) {
        if (!part.instance.isDeletedFast()) part.instance.destroy();
    }

    private void retireUnseenBeaconLensAssets() {
        BlockTextureManager textures = BlockTextureManager.get();
        Iterator<BeaconLensAssets> iterator = beaconLensAssets.values().iterator();
        while (iterator.hasNext()) {
            BeaconLensAssets assets = iterator.next();
            if (assets.lastSeenFrame == frameIndex()) {
                continue;
            }
            iterator.remove();
            destroyBeaconLensAssets(textures, assets);
        }
    }

    private static void destroyBeaconLensAssets(
            BlockTextureManager textures, BeaconLensAssets assets) {
        if (!assets.mesh.isDeletedFast()) {
            assets.mesh.destroy();
        }
        if (textures != null) {
            textures.destroyEmissionScaledAtlasMaterial(assets.material);
        } else if (!assets.material.isDeleted()) {
            assets.material.destroy();
        }
    }

    /** 按需创建关闭自发光的图集裁切材质。所有已熄灭部件共享它，纹理仍由方块图集管理器持有。 */
    private RemixMaterial dousedAtlasMaterial(BlockTextureManager textures) {
        if (dousedAtlasMaterial == null || dousedAtlasMaterial.isDeleted()) {
            dousedAtlasMaterial = textures.createEmissionScaledAtlasMaterial(0.0f);
        }
        return dousedAtlasMaterial;
    }

    private void clearDousedAtlasMaterial() {
        if (dousedAtlasMaterial == null) {
            return;
        }
        BlockTextureManager textures = BlockTextureManager.get();
        if (textures != null) {
            textures.destroyEmissionScaledAtlasMaterial(dousedAtlasMaterial);
        } else if (!dousedAtlasMaterial.isDeleted()) {
            dousedAtlasMaterial.destroy();
        }
        dousedAtlasMaterial = null;
    }

    private void clearBeaconLensAssets() {
        BlockTextureManager textures = BlockTextureManager.get();
        for (BeaconLensAssets assets : beaconLensAssets.values()) {
            destroyBeaconLensAssets(textures, assets);
        }
        beaconLensAssets.clear();
    }

    // 逐实体提交。

    /** 仅给绘制根节点添加平移，不改变实体实际位置和已捕获的刚性部件变换。 */
    public void submitEntity(
            CapturedEntity result, double offsetX, double offsetY, double offsetZ) {
        Transform worldTransform = buildWorldTransform(
                result.worldX() + offsetX,
                result.worldY() + offsetY,
                result.worldZ() + offsetZ);
        submitEntity(result, worldTransform, baseCategoryFlags(result), NO_EXTRA_CATEGORIES);
    }

    /** 在世界位置提交捕获对象。基础分类由捕获结果提供，额外的所有者分类由策略添加。 */
    void submitEntity(CapturedEntity result, PartCategoryPolicy policy) {
        Transform worldTransform =
                buildWorldTransform(result.worldX(), result.worldY(), result.worldZ());
        submitEntity(result, worldTransform, baseCategoryFlags(result), policy);
    }

    /**
     * 统一提交入口，显式传入对象到世界的根变换和基础分类。世界坐标形式会从捕获结果推导这些值，
     * 跟随相机的视图模型则直接传入。每个部件继承 {@code baseCategoryFlags}，
     * {@code policy} 可按画布角色添加分类，使需要贴花和不需要贴花的对象共用同一路径。
     *
     * <p>任一部件提交失败时，先移除所属对象保留的全部部件，再抛出异常。
     * 调用方即使捕获异常也不会留下只画了一半的对象，下一次成功提交时会重新构建。
     */
    void submitEntity(CapturedEntity result,
                      Transform worldTransform,
                      int baseCategoryFlags,
                      PartCategoryPolicy policy) {
        if (result.layers().isEmpty()) return;

        collectCanvasBases(result);
        // 图层序号来自实体第一次请求该层的时刻。不能按当前列表位置重新编号，以免跳过某些层后外壳距离变化。
        try {
            for (CapturedEntityLayer layer : result.layers()) {
                submitLayer(result, layer, worldTransform, baseCategoryFlags, policy, layer.layerIndex());
            }
        } catch (RuntimeException | Error failure) {
            // 提交失败时，前面的部件已更新而后面的部件仍停在旧姿态。退役整个所有者，避免场景里留下不完整的模型。
            retainedEntityParts.discardOwner(result.owner(), RemixEntitySubmitter::destroyRetainedPart);
            throw failure;
        }
    }

    private void submitLayer(CapturedEntity result,
                             CapturedEntityLayer layer,
                             Transform worldTransform,
                             int baseCategoryFlags,
                             PartCategoryPolicy policy,
                             int layerIndex) {
        EntityTextureKey texId = layer.textureId();
        if (texId == null) return;
        EntitySurfaceMode surfaceMode = playerSkinSurfaceMode(
                layer.surfaceMode(),
                layer.isVanillaPlayerSkinLayer(result.owner()));

        CapturedEntityGeometry consumer = layer.geometry();
        // 按部件数量判断是否为空。纯长方体图层没有显式捕获的顶点，但仍有需要提交的几何。
        if (consumer.getPartCount() == 0) return;

        long frame = frameIndex();
        if (dynamicTextureCheckFrames.put(texId, frame) != frame) {
            refreshDynamicTexture(texId);
        }

        // 部件在捕获阶段记录。四边形闭合时计算几何哈希，避免在提交阶段再次遍历全部顶点。
        canvasReader.beginLayer(texId, layer.surfaceMode());
        // 同一画布的连续图案最终合并为一个网格，等连续段结束后再统一提交。
        boolean glyphs = surfaceMode == EntitySurfaceMode.CUTOUT && textureSource.isGlyphPage(texId);
        int canvasFirstPart = 0;
        int canvasPatternCount = 0;
        int textureCategoryFlags = additionalCategoryFlagsForTexture(texId, baseCategoryFlags);
        int patternCategoryFlags = baseCategoryFlags | textureCategoryFlags
                | policy.categoryFlags(PatternCanvasRole.PATTERN);
        for (int part = 0, partCount = consumer.getPartCount(); part < partCount; part++) {
            Object sides = consumer.getPartSides(part);
            int bone = consumer.getPartBone(part);
            // 画布角色只适用于白色长方体及实例染色。按顶点哈希的部件已包含颜色，不能再重复染色。
            PatternCanvasRole role = sides == null
                    ? PatternCanvasRole.NONE
                    : canvasReader.next(sides, bone);
            if (role == PatternCanvasRole.PATTERN) {
                if (canvasPatternCount == 0) canvasFirstPart = part;
                canvasPatternCount++;
                continue;
            }
            if (canvasPatternCount > 0) {
                submitCanvasPatterns(result, consumer, canvasFirstPart, canvasPatternCount,
                        texId, surfaceMode, layerIndex, worldTransform, patternCategoryFlags);
                canvasPatternCount = 0;
            }
            if (canvasReader.isBacking(role, sides, bone)) continue;
            EntitySurfaceMode partMode = surfaceMode;
            if (glyphs && sides == null && consumer.getPartVertexCount(part) > 0) {
                partMode = glyphSurfaceMode(consumer.getColors()[consumer.getPartStart(part)]);
            }
            submitRigidPart(result, consumer, part, texId,
                    dousedSurfaceMode(texId,
                            atlasSurfaceMode(texId, partMode, consumer.getPartBlockItemLayer(part),
                                    baseCategoryFlags),
                            consumer.isPartDoused(part)),
                    layer.topology(), layer.transientGeometry(), layerIndex,
                    shellLayerFor(layerIndex, canvasReader.depth(), role), role,
                    worldTransform, baseCategoryFlags | textureCategoryFlags
                            | policy.categoryFlags(role));
        }
        if (canvasPatternCount > 0) {
            submitCanvasPatterns(result, consumer, canvasFirstPart, canvasPatternCount,
                    texId, surfaceMode, layerIndex, worldTransform, patternCategoryFlags);
        }
    }

    /** 只补偿实际缩小的视图模型，第三人称、掉落物、展示实体和隐藏的玩家投影仍使用世界尺度。 */
    static EntitySurfaceMode atlasSurfaceMode(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                                              int blockItemLayer, int baseCategoryFlags) {
        if (blockItemLayer == EntityRenderContext.STAINED_GLASS_ITEM) {
            if ((baseCategoryFlags & InstanceCategoryBit.VIEW_MODEL) != 0
                    && BLOCK_ATLAS_TEXTURE.equals(texId)
                    && (surfaceMode == EntitySurfaceMode.TRANSLUCENT
                        || surfaceMode == EntitySurfaceMode.CUTOUT
                        || surfaceMode == EntitySurfaceMode.OPAQUE)) {
                return EntitySurfaceMode.VIEW_MODEL_STAINED_GLASS;
            }
            blockItemLayer = BlockTextureManager.L_TRANS;
        }
        return atlasSurfaceMode(texId, surfaceMode, blockItemLayer);
    }

    /**
     * 原版会把不透明物品送入半透明层，不能只凭该层判断材质。按物品实际所属方块
     * 恢复普通冰、透明玻璃等专用材质，其他普通物品仍使用图集裁切路径。
     */
    static EntitySurfaceMode atlasSurfaceMode(EntityTextureKey texId, EntitySurfaceMode surfaceMode,
                                              int blockItemLayer) {
        if (!BLOCK_ATLAS_TEXTURE.equals(texId)) {
            return surfaceMode;
        }
        if (blockItemLayer == BlockTextureManager.L_ICE) {
            return EntitySurfaceMode.ICE;
        }
        if (blockItemLayer == BlockTextureManager.L_GLASS) {
            return EntitySurfaceMode.GLASS;
        }
        if (surfaceMode != EntitySurfaceMode.TRANSLUCENT
                || blockItemLayer == BlockTextureManager.L_TRANS) {
            return surfaceMode;
        }
        return EntitySurfaceMode.CUTOUT;
    }

    /** 熄灭的手持物仍沿用方块图集的裁切，但不再从纹理发光。普通冰和玻璃不进入此路径。 */
    static EntitySurfaceMode dousedSurfaceMode(EntityTextureKey texId,
                                               EntitySurfaceMode narrowed,
                                               boolean doused) {
        return doused
                && narrowed == EntitySurfaceMode.CUTOUT
                && BLOCK_ATLAS_TEXTURE.equals(texId)
                ? EntitySurfaceMode.DOUSED
                : narrowed;
    }

    /** 对应的世界尺度图集材质也用于视图模型专用材质不可用时的回退。 */
    static int atlasLayerType(EntitySurfaceMode surfaceMode) {
        switch (surfaceMode) {
            case TRANSLUCENT:
            case VIEW_MODEL_STAINED_GLASS:
                return BlockTextureManager.L_TRANS;
            case GLASS:
                return BlockTextureManager.L_GLASS;
            case ICE:
                return BlockTextureManager.L_ICE;
            default:
                return BlockTextureManager.L_CUTOUT;
        }
    }

    /** 原版使用半透明层绘制整个玩家模型，以支持外层皮肤的透明度。将其按裁切处理，避免不透明的身体进入无序混合路径而显得半透明。 */
    static EntitySurfaceMode playerSkinSurfaceMode(
            EntitySurfaceMode capturedMode, boolean vanillaPlayerSkinLayer) {
        return vanillaPlayerSkinLayer && capturedMode == EntitySurfaceMode.TRANSLUCENT
                ? EntitySurfaceMode.CUTOUT
                : capturedMode;
    }

    /** 识别长方体在旗帜或盾牌画布上的作用。原版先用实心层写入深度，再按作者顺序绘制染色底面和图案，其余支架部件也位于实心层。 */
    enum PatternCanvasRole {
        /** 不属于图案图集。 */
        NONE,
        /** 图案图集的实心部分，包括立杆、横杆、把手或未染色的深度底面。 */
        FRAME,
        /** 图案图集半透明层中的首个长方体，代表已染色的底面。 */
        BASE,
        /** 半透明层中后续各长方体分别对应一层图案，按顺序烘焙到同一画布网格。 */
        PATTERN
    }

    /** 根据画布角色取得附加分类，与部件原有标记按位合并。具体分类由所有者决定。 */
    @FunctionalInterface
    interface PartCategoryPolicy {
        int categoryFlags(PatternCanvasRole role);
    }

    /** 不添加额外分类，保留捕获时的全部基础标记。 */
    static final PartCategoryPolicy NO_EXTRA_CATEGORIES = role -> 0;

    /**
     * 按同一长方体和相同姿态识别画布。原版先在不透明层绘制未染色的深度底面，
     * 再在无描边半透明层绘制染色底面，随后依次绘制图案。同姿态的连续半透明长方体组成一幅画布，
     * 首个为底面，其余图案深度依次增加，无须依赖精灵名称或纹理矩形。
     *
     * <p>双手持盾或成叠掉落的旗帜会在一次捕获中出现多个画布。深度底面只能与自身的染色底面匹配，
     * 因此有图案盾牌旁边无图案的盾牌仍保留盾面。不透明层先于半透明层提交，必须在
     * {@code beginEntity} 后对所有层预先调用 {@code collectBases}。随后按层调用
     * {@code beginLayer}，再依次对长方体调用 {@code next}，{@code depth()} 只代表最近分类的部件。
     */
    static final class CanvasReader {
        private static final int FLOATS_PER_BONE = 12;

        private float[] boneData;
        private final List<Object> baseSides = new ArrayList<>();
        private final IntArrayList baseBones = new IntArrayList();

        private boolean canvasLayer;
        private PatternCanvasRole solidRole;
        private boolean runOpen;
        private Object runSides;
        private int runBone;
        private int depth;

        /** 开启一次捕获。每个骨骼编号对应 boneData 中连续的十二个浮点数。 */
        void beginEntity(float[] boneData) {
            this.boneData = boneData;
            baseSides.clear();
            baseBones.clear();
        }

        /** 记录当前层的画布底面；只有半透明的图案图集层包含此类底面。 */
        void collectBases(EntityTextureKey texId, EntitySurfaceMode layerMode,
                          CapturedEntityGeometry consumer) {
            beginLayer(texId, layerMode);
            if (!canvasLayer) return;
            for (int part = 0, partCount = consumer.getPartCount(); part < partCount; part++) {
                Object sides = consumer.getPartSides(part);
                if (sides == null) continue;
                int bone = consumer.getPartBone(part);
                if (next(sides, bone) == PatternCanvasRole.BASE) {
                    baseSides.add(sides);
                    baseBones.add(bone);
                }
            }
        }

        /** 开始处理新图层，后续按部件顺序分类各长方体。 */
        void beginLayer(EntityTextureKey texId, EntitySurfaceMode layerMode) {
            boolean patternAtlas = needsVertexColorBlend(texId);
            canvasLayer = patternAtlas && layerMode == EntitySurfaceMode.TRANSLUCENT;
            solidRole = patternAtlas ? PatternCanvasRole.FRAME : PatternCanvasRole.NONE;
            runOpen = false;
            depth = 0;
        }

        /** 根据当前骨骼判断下一长方体的角色。 */
        PatternCanvasRole next(Object sides, int bone) {
            if (!canvasLayer) return solidRole;
            if (runOpen && sides == runSides && samePose(bone, runBone)) {
                depth++;
                return PatternCanvasRole.PATTERN;
            }
            runOpen = true;
            runSides = sides;
            runBone = bone;
            depth = 0;
            return PatternCanvasRole.BASE;
        }

        /** 返回最近一次分类的画布深度。底面为零，其余图案依绘制次序递增。 */
        int depth() {
            return depth;
        }

        /** 检测与染色底面同姿态的原版深度底面。光追无需这个白色遮挡面，保留会在布面后透出白色。支架、把手以及没有对应底面的盾牌不应被丢弃。 */
        boolean isBacking(PatternCanvasRole role, Object sides, int bone) {
            if (role != PatternCanvasRole.FRAME || sides == null) return false;
            for (int i = 0, n = baseSides.size(); i < n; i++) {
                if (baseSides.get(i) == sides && samePose(bone, baseBones.getInt(i))) return true;
            }
            return false;
        }

        /** 同一画布的各层从相同矩阵栈状态开始并应用相同模型旋转，可精确比较姿态。 */
        private boolean samePose(int bone, int other) {
            int a = bone * FLOATS_PER_BONE;
            int b = other * FLOATS_PER_BONE;
            for (int i = 0; i < FLOATS_PER_BONE; i++) {
                if (Float.floatToIntBits(boneData[a + i])
                        != Float.floatToIntBits(boneData[b + i])) {
                    return false;
                }
            }
            return true;
        }
    }

    /** 网格外壳通常使用图层序号。画布底面和图案共用一个渲染层，必须额外计入画布深度以防共面冲突。 */
    static int shellLayerFor(int layerIndex, int canvasDepth, PatternCanvasRole role) {
        return role == PatternCanvasRole.BASE || role == PatternCanvasRole.PATTERN
                ? layerIndex + canvasDepth
                : layerIndex;
    }

    private final CanvasReader canvasReader = new CanvasReader();

    private void collectCanvasBases(CapturedEntity result) {
        canvasReader.beginEntity(result.boneData());
        for (CapturedEntityLayer layer : result.layers()) {
            EntityTextureKey texId = layer.textureId();
            if (texId == null) continue;
            canvasReader.collectBases(texId, layer.surfaceMode(), layer.geometry());
        }
    }

    /** 潜行名牌的字形只有约 13% 不透明度。保留其顶点透明度，正常文字仍做覆盖率测试。 */
    static EntitySurfaceMode glyphSurfaceMode(int argb) {
        return (argb >>> 24) <= COVERAGE_ALPHA_REFERENCE
                ? EntitySurfaceMode.TRANSLUCENT : EntitySurfaceMode.CUTOUT;
    }

    private static boolean isDynamicMapTexture(EntityTextureKey textureId) {
        return textureId.namespace().equals(EntityTextureKey.DEFAULT_NAMESPACE)
                && textureId.path().startsWith(DYNAMIC_MAP_TEXTURE_PREFIX);
    }

    /**
     * 第一人称手持地图经缩放后，标记与纸面的间距可能在视角变换时被舍入。
     * 仅给手持地图的标记使用运行时的贴花偏移。物品展示框中的地图保留原版间距。
     *
     * <p>手持物品的火焰和烟雾沿用粒子分类，与放置的火把一样在透明层中混合。
     */
    static int additionalCategoryFlagsForTexture(EntityTextureKey textureId, int baseCategoryFlags) {
        if (MAP_DECORATIONS_ATLAS_TEXTURE.equals(textureId)) {
            return (baseCategoryFlags & InstanceCategoryBit.VIEW_MODEL) != 0
                    ? InstanceCategoryBit.DECAL_STATIC
                    : InstanceCategoryBit.DECAL_NO_OFFSET;
        }
        if (PARTICLE_ATLAS_ID.equals(textureId)) {
            return InstanceCategoryBit.PARTICLE;
        }
        return 0;
    }

    /** 地图、地图标记和字形采用一半覆盖率作为裁切阈值，使多级纹理边缘仍贴合原始轮廓。其他纹理按原版显示所有非零透明度像素。 */
    static int cutoutAlphaReferenceValue(EntityTextureKey textureId, boolean glyphPage) {
        return isDynamicMapTexture(textureId)
                || MAP_DECORATIONS_ATLAS_TEXTURE.equals(textureId)
                || glyphPage
                ? COVERAGE_ALPHA_REFERENCE
                : DEFAULT_CUTOUT_ALPHA_REFERENCE;
    }

    private void submitRigidPart(CapturedEntity result,
                                 CapturedEntityGeometry consumer,
                                 int partIndex,
                                 EntityTextureKey texId,
                                 EntitySurfaceMode surfaceMode,
                                 EntityTopology topology,
                                 boolean transientGeometry,
                                 int layerIndex,
                                 int shellLayer,
                                 PatternCanvasRole role,
                                 Transform worldTransform,
                                 int categoryFlags) {
        int startVertex = consumer.getPartStart(partIndex);
        int vertexCount = consumer.getPartVertexCount(partIndex);
        Object sides = consumer.getPartSides(partIndex);
        Object sprite = consumer.getPartSprite(partIndex);
        // 缓存键与实际材质都由当前部件最终确定的表面模式生成，避免复用材质不一致的网格。
        rigidMeshLookupKey.setLayer(texId, surfaceMode, shellLayer);
        if (sides != null) {
            rigidMeshLookupKey.setCuboid(sides, sprite);
        } else {
            rigidMeshLookupKey.setHashed(topology, vertexCount, consumer.getPartHash(partIndex));
        }
        // 仅在未命中缓存或身份改变时生成不可变键，稳定状态下不再分配。
        pendingPartKey = null;
        // 长方体按烘焙后的不可变几何身份共享网格，无须逐帧重建。
        int beaconLensKind = submissionAdapter.beaconLensKind(result.owner(), sprite);
        Object beacon = beaconLensKind == EntitySubmissionAdapter.BEACON_LENS_NONE
                ? null
                : result.owner();
        boolean emissiveBeaconLens =
                beaconLensKind == EntitySubmissionAdapter.BEACON_LENS_EMISSIVE;
        RemixMesh mesh = emissiveBeaconLens
                ? acquireBeaconLensMesh(
                        beacon, vertexCount, texId, shellLayer, sides, sprite)
                : transientGeometry && sides == null
                        ? createTransientMesh(consumer, startVertex, vertexCount,
                                texId, surfaceMode, topology, shellLayer)
                        : acquirePooledMesh(consumer, startVertex, vertexCount,
                                texId, surfaceMode, topology, shellLayer, sides, sprite);
        if (mesh == null) return;

        drawRetainedPart(result, consumer.getPartBone(partIndex), layerIndex, partIndex,
                categoryFlags, mesh,
                blendExtForPart(
                        texId,
                        surfaceMode,
                        sides != null,
                        consumer.getPartTint(partIndex),
                        role,
                        beacon != null),
                worldTransform);
    }

    private RemixMesh acquireBeaconLensMesh(
            Object beacon,
            int vertexCount,
            EntityTextureKey textureId,
            int shellLayer,
            Object sides,
            Object sprite) {
        if (sides == null) {
            return null;
        }
        BlockTextureManager textures = BlockTextureManager.get();
        if (textures == null || !textures.isInitialized()) {
            return null;
        }

        BeaconLensAssets assets = beaconLensAssets.get(beacon);
        if (assets != null
                && (assets.mesh.isDeletedFast()
                        || assets.material.isDeleted()
                        || assets.sides != sides
                        || assets.sprite != sprite)) {
            destroyBeaconLensAssets(textures, assets);
            beaconLensAssets.remove(beacon);
            assets = null;
        }

        float intensityMultiplier = submissionAdapter.beaconIntensityMultiplier(beacon);
        if (assets == null) {
            RemixMaterial material =
                    textures.createEmissionScaledAtlasMaterial(
                            beaconLensMaterialMultiplier(intensityMultiplier));
            if (material == null) {
                return null;
            }
            rebuildScratch.clear();
            rebuildScratch.emitCuboid(sides, 0xFFFFFFFF, 0, sprite);
            rebuildScratch.finishOpenVertex();
            RemixMesh mesh = createMeshWithMaterial(
                    rebuildScratch,
                    0,
                    vertexCount,
                    textureId,
                    EntityTopology.QUADS,
                    shellLayer,
                    material);
            if (mesh == null) {
                textures.destroyEmissionScaledAtlasMaterial(material);
                return null;
            }
            assets = new BeaconLensAssets(
                    material,
                    mesh,
                    sides,
                    sprite,
                    intensityMultiplier,
                    frameIndex());
            beaconLensAssets.put(beacon, assets);
        } else {
            if (Float.compare(assets.intensityMultiplier, intensityMultiplier) != 0) {
                textures.updateEmissionScaledAtlasMaterial(
                        assets.material, beaconLensMaterialMultiplier(intensityMultiplier));
                assets.intensityMultiplier = intensityMultiplier;
            }
            assets.lastSeenFrame = frameIndex();
        }
        return assets.mesh;
    }

    static float beaconLensMaterialMultiplier(float intensityMultiplier) {
        return intensityMultiplier * COPPER_BEACON_LENS_EMISSION_SCALE;
    }

    /** 将当前画布从 firstPart 开始的 patternCount 层图案按绘制顺序烘焙成一个网格，沿用首个图案的槽位和姿态。每层染色写入顶点，整个图案栈作为保留实例提交。 */
    private void submitCanvasPatterns(CapturedEntity result,
                                      CapturedEntityGeometry consumer,
                                      int firstPart,
                                      int patternCount,
                                      EntityTextureKey texId,
                                      EntitySurfaceMode surfaceMode,
                                      int layerIndex,
                                      Transform worldTransform,
                                      int categoryFlags) {
        rigidMeshLookupKey.setLayer(texId, surfaceMode, layerIndex);
        rigidMeshLookupKey.setCanvas(consumer.getPartSides(firstPart), consumer, firstPart, patternCount);
        pendingPartKey = null;
        RemixMesh mesh = pooledMesh();
        if (mesh == null) {
            RigidMeshKey meshKey = rigidMeshLookupKey.immutableCopy();
            pendingPartKey = meshKey;
            rebuildScratch.clear();
            emitCanvasPatterns(rebuildScratch, consumer, firstPart, patternCount, layerIndex);
            rebuildScratch.finishOpenVertex();
            // 各层深度已写入顶点，合并网格的外壳偏移应从零开始。
            mesh = createRigidMesh(meshKey, rebuildScratch, 0, rebuildScratch.getVertexCount(),
                    texId, surfaceMode, EntityTopology.QUADS, 0);
            if (mesh == null) return;
        }
        drawRetainedPart(result, consumer.getPartBone(firstPart), layerIndex, firstPart,
                categoryFlags, mesh, BANNER_PATTERN_BLEND, worldTransform);
    }

    /**
     * 把从 {@code firstPart} 开始的 {@code patternCount} 个连续图案展开到临时缓冲区。
     * 同一个长方体上的每层按顺序写入各自的纹理坐标和颜色，第 k 层沿面法线外移
     * {@code shellLayer + k + 1} 层，使图案在不透明底面之前。手持画布的图案作为普通几何绘制，
     * 仍然依赖深度排序。
     *
     * <p>合并后的网格以外壳层 0 构造，不进入 {@code shellOffsets} 的整体膨胀过程。
     * 各面单独外移可能在拐角露出窄缝，缝下只有同一画布的染色底面。
     */
    static void emitCanvasPatterns(CapturedEntityGeometry scratch, CapturedEntityGeometry source,
                                   int firstPart, int patternCount, int shellLayer) {
        Object sides = source.getPartSides(firstPart);
        for (int layer = 0; layer < patternCount; layer++) {
            int part = firstPart + layer;
            scratch.emitCuboid(sides, source.getPartTint(part), 0, source.getPartSprite(part),
                    (shellLayer + layer + 1) * SHELL_OFFSET);
        }
    }

    /** 保留单个部件的场景实例，用骨骼计算姿态。只有变换、网格、分类或混合状态发生变化时才更新原生句柄。 */
    private void drawRetainedPart(CapturedEntity result,
                                  int bone, int layerIndex, int partIndex, int categoryFlags,
                                  RemixMesh mesh, InstanceInfoBlendEXT blendExt,
                                  Transform worldTransform) {
        composeRigidTransform(worldTransform, result.boneData(), result.boneCount(),
                bone, reusableRigidTransform);

        pendingPartMesh = mesh;
        RetainedEntityPart part = retainedEntityParts.retain(
                result.owner(), categoryFlags, layerIndex, partIndex,
                PART_REUSABLE,
                PENDING_PART_FACTORY,
                RemixEntitySubmitter::destroyRetainedPart);

        if (!Arrays.equals(part.transform.matrix, reusableRigidTransform.matrix)) {
            System.arraycopy(reusableRigidTransform.matrix, 0,
                    part.transform.matrix, 0, reusableRigidTransform.matrix.length);
            part.instance.setTransform(part.transform);
        }
        part.instance
                .setMesh(mesh)
                .setCategoryFlags(categoryFlags)
                .setBlendExt(blendExt)
                .setDoubleSided(true);
        part.instance.drawFast(api);
        if (!rigidMeshLookupKey.equals(part.meshKey)) {
            part.meshKey = pendingPartKey != null ? pendingPartKey : rigidMeshLookupKey.immutableCopy();
        }
        lastDrawCount++;
    }

    /** 按当前临时键查找仍然有效的池化网格，未命中返回空值。若底层网格已销毁，先移除失效条目。 */
    private RemixMesh pooledMesh() {
        PooledMesh pooled = rigidMeshPool.get(rigidMeshLookupKey);
        if (pooled == null) return null;
        if (pooled.mesh.isDeletedFast()) {
            rigidMeshPool.remove(rigidMeshLookupKey);
            return null;
        }
        pooled.lastUsedFrame = frameIndex();
        return pooled.mesh;
    }

    /** 命中时直接复用网格；未命中时构造网格并保存不可变键。 */
    private RemixMesh acquirePooledMesh(CapturedEntityGeometry consumer,
                                        int startVertex,
                                        int vertexCount,
                                        EntityTextureKey texId,
                                        EntitySurfaceMode surfaceMode,
                                        EntityTopology topology,
                                        int shellLayer,
                                        Object sides,
                                        Object sprite) {
        RemixMesh pooled = pooledMesh();
        if (pooled != null) return pooled;

        RigidMeshKey meshKey = rigidMeshLookupKey.immutableCopy();
        pendingPartKey = meshKey;
        if (sides == null) {
            return createRigidMesh(meshKey, consumer, startVertex, vertexCount,
                    texId, surfaceMode, topology, shellLayer);
        }
        // 重建与直接捕获共用顶点生成器和表面构造函数，避免两个几何路径产生差异。
        rebuildScratch.clear();
        // 网格本身烘焙为白色，不包含实例染色，变色后仍可复用。精灵坐标变换属于几何本身，必须保留。
        rebuildScratch.emitCuboid(sides, 0xFFFFFFFF, 0, sprite);
        rebuildScratch.finishOpenVertex();
        // 无论渲染层采用何种拓扑，模型长方体都由四边形组成。
        return createRigidMesh(meshKey, rebuildScratch, 0, vertexCount,
                texId, surfaceMode, EntityTopology.QUADS, shellLayer);
    }

    private RetainedEntityPart createPendingRetainedPart() {
        RigidMeshKey key = pendingPartKey != null ? pendingPartKey : rigidMeshLookupKey.immutableCopy();
        RemixInstance instance = new RemixInstance(pendingPartMesh);
        // 向实例存储登记，关闭时统一清空清理队列。
        RemixInstanceStore.get().create(instance);
        return new RetainedEntityPart(instance, key);
    }

    private final RigidMeshLookupKey rigidMeshLookupKey = new RigidMeshLookupKey();
    /** 按动态纹理记录帧序号，避免同一纹理在不同图层中重复刷新。 */
    private final Object2LongOpenHashMap<EntityTextureKey> dynamicTextureCheckFrames =
            new Object2LongOpenHashMap<>();

    /** 按画布角色和染色值复用混合扩展。脏状态以引用变化为准，因此相同参数必须返回同一对象。 */
    private final Long2ObjectOpenHashMap<InstanceInfoBlendEXT> tintBlendCache =
            new Long2ObjectOpenHashMap<>();

    InstanceInfoBlendEXT blendExtForPart(
            EntityTextureKey textureId,
            EntitySurfaceMode surfaceMode,
            boolean cuboid,
            int tintColor,
            PatternCanvasRole role,
            boolean placedBeaconLens) {
        return placedBeaconLens
                ? internedTintBlend(PatternCanvasRole.NONE, tintColor)
                : blendExtFor(textureId, surfaceMode, cuboid, tintColor, role);
    }

    /**
     * 按颜色来源和目标材质选择纹理阶段。白色长方体使用实例染色，其余部件与合并图案使用顶点色。
     * 每种形状只需一种颜色来源。颜色阶段可另乘纹理因子，透明度阶段只接受两个输入。
     *
     * <ol>
     * <li>方块图集沿用地形实例的混合状态，使手持方块与放置状态一致。白色顶点不改变相乘结果。</li>
     * <li>图案图集中的普通顶点网格，例如附魔盾牌的把手和底板，从顶点读取颜色和覆盖率并混合透明度。</li>
     * <li>通过长方体路径提交的画布按角色选择。染色底面将纹理乘以染色，覆盖率只取纹理本身的
     * 透明度并关闭混合。图案层的染色已烘焙进顶点，沿用上一项。框架不染色，进入常规路径。</li>
     * <li>其他部件按顶点色调制，染色长方体则使用缓存的染色参数。</li>
     * </ol>
     *
     * <p>长方体捕获能透过 {@code SpriteTexturedVertexConsumer} 拿到白色网格和实例染色，
     * 因此画布底面无法从顶点获得染色。图案材质采用绘制调用提供的透明度状态，混合由本方法决定。
     */
    InstanceInfoBlendEXT blendExtFor(EntityTextureKey textureId,
                                     EntitySurfaceMode surfaceMode,
                                     boolean cuboid,
                                     int tintColor,
                                     PatternCanvasRole role) {
        if (BLOCK_ATLAS_TEXTURE.equals(textureId)) {
            return surfaceMode == EntitySurfaceMode.TRANSLUCENT
                    || surfaceMode == EntitySurfaceMode.VIEW_MODEL_STAINED_GLASS
                    || surfaceMode == EntitySurfaceMode.GLASS
                    || surfaceMode == EntitySurfaceMode.ICE
                    ? BlockTextureManager.ATLAS_TRANSLUCENT_BLEND
                    : BlockTextureManager.ATLAS_CUTOUT_BLEND;
        }
        if (needsVertexColorBlend(textureId)) {
            if (!cuboid || role == PatternCanvasRole.PATTERN) return BANNER_PATTERN_BLEND;
            if (role == PatternCanvasRole.BASE) return internedTintBlend(role, tintColor);
        }
        if (!cuboid || tintColor == 0xFFFFFFFF) {
            // 没有混合扩展时运行时不会读取顶点颜色。非长方体部件只在顶点携带颜色，必须启用调制。
            return VERTEX_COLOR_MODULATE;
        }
        return internedTintBlend(PatternCanvasRole.NONE, tintColor);
    }

    private InstanceInfoBlendEXT internedTintBlend(PatternCanvasRole role, int tintColor) {
        // 循环变色可能产生无限多的颜色键。扩展对象小且易重建，达到容量后整体清空。
        if (tintBlendCache.size() > 4096) {
            tintBlendCache.clear();
        }
        long key = ((long) role.ordinal() << 32) | (tintColor & 0xFFFFFFFFL);
        InstanceInfoBlendEXT ext = tintBlendCache.get(key);
        if (ext == null) {
            ext = tintBlend(role, tintColor);
            tintBlendCache.put(key, ext);
        }
        return ext;
    }

    /** 构造可按长方体染色和画布角色复用的混合扩展。 */
    static InstanceInfoBlendEXT tintBlend(PatternCanvasRole role, int tintColor) {
        switch (role) {
            case BASE:
                return canvasBaseBlend(tintColor);
            case NONE:
            case FRAME:
                return tintModulateBlend(tintColor);
            case PATTERN:
                throw new IllegalArgumentException(
                        "a pattern stack carries its dyes as vertex colour, not as a tint");
            default:
                throw new IllegalStateException("Unknown canvas role");
        }
    }

    /** 颜色和透明度都乘以染色值，使长方体可以随实例渐隐。 */
    static InstanceInfoBlendEXT tintModulateBlend(int tintColor) {
        InstanceInfoBlendEXT ext = new InstanceInfoBlendEXT();
        ext.textureColorArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TEXTURE;
        ext.textureColorArg2Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TFACTOR;
        ext.textureColorOperation = InstanceInfoBlendEXT.RT_TEX_OP_MODULATE;
        // 监守者渐隐及湿狼染色还依赖透明度分量。
        ext.textureAlphaArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TEXTURE;
        ext.textureAlphaArg2Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TFACTOR;
        ext.textureAlphaOperation = InstanceInfoBlendEXT.RT_TEX_OP_MODULATE;
        ext.tFactor = tintColor;
        return ext;
    }

    /** 画布底色与染色相乘，透明度只取自纹理，关闭混合以保留实心底面。 */
    static InstanceInfoBlendEXT canvasBaseBlend(int tintColor) {
        InstanceInfoBlendEXT ext = new InstanceInfoBlendEXT();
        ext.textureColorArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TEXTURE;
        ext.textureColorArg2Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TFACTOR;
        ext.textureColorOperation = InstanceInfoBlendEXT.RT_TEX_OP_MODULATE;
        ext.textureAlphaArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_TEXTURE;
        ext.textureAlphaArg2Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_NONE;
        ext.textureAlphaOperation = InstanceInfoBlendEXT.RT_TEX_OP_SELECT_ARG1;
        ext.tFactor = tintColor;
        return ext;
    }

    /** 所有者策略追加分类前，每个捕获部件自带的基础分类。 */
    private static int baseCategoryFlags(CapturedEntity result) {
        if (result.firstPersonLocalPlayer()) {
            return InstanceCategoryBit.THIRD_PERSON_PLAYER_MODEL | InstanceCategoryBit.THIRD_PERSON_PLAYER_BODY;
        }
        return 0;
    }

    // 网格构造。

    /** 计算部件内第 quadIndex 个四边形的表面偏移。普通部件按外壳层偏移，文字还要按绘制顺序沿法线递增。 */
    static float surfaceDepth(boolean text, int shellLayer, int quadIndex) {
        return text
                ? shellLayer * TEXT_LAYER_STEP + quadIndex * TEXT_QUAD_STEP
                : shellLayer * SHELL_OFFSET;
    }

    /** 判断顶点是否位于面上时允许的平面距离误差，单位为方块。 */
    private static final float SHELL_PLANE_EPSILON = 1.0e-5f;
    /** 判断顶点是否位于面内时，允许超出边界的距离占边长的比例。 */
    private static final float SHELL_EXTENT_EPSILON = 1.0e-4f;

    /**
     * 为 {@code [start, start + count)} 的顶点计算外壳偏移，将结果写入 {@code ox}、
     * {@code oy}、{@code oz} 的 {@code index - start} 位置。
     *
     * <p>各面沿自身法线外移 {@code depth}。顶点必须沿其所在各面的不同法线之和外移，
     * 包含拐角相接和一个拐角落在另一面中间的 T 形接缝，否则外壳会在边缘裂开。
     * 直角相交时偏移量精确，旋转面可能偏大但不到两倍。共面只计一次。
     * 零厚度长方体的两个面互为反向，求和时排除自身的反向面，薄片才能沿两面扩展为薄盒。
     *
     * <p>若 {@code cardFace >= 0} 指向保留完整正反面的物品薄片顶点，则只保留沿该面法线的偏移。
     * 此时轮廓取决于纹理透明度，沿面内方向移动像素边沿的侧面会令侧面与轮廓分离，产生细缝。
     * 薄片可以加厚，以保证覆盖层离开正反面，但不能在面内扩张。
     * 按不透明像素重建的物品本身就是闭合外壳，无须特殊处理。
     *
     * <p>只有四边形层需要检查顶点所在的面。三角形条带仅焊接坐标完全相同的顶点。
     */
    static void shellOffsets(float[] px, float[] py, float[] pz,
                             float[] nx, float[] ny, float[] nz,
                             int start, int count, float depth,
                             EntityTopology topology, int cardFace,
                             float[] ox, float[] oy, float[] oz) {
        if (depth == 0.0f) {
            Arrays.fill(ox, 0, count, 0.0f);
            Arrays.fill(oy, 0, count, 0.0f);
            Arrays.fill(oz, 0, count, 0.0f);
            return;
        }
        if (topology == EntityTopology.QUADS) {
            quadShellOffsets(px, py, pz, nx, ny, nz, start, count, depth, cardFace, ox, oy, oz);
        } else {
            sharedPositionShellOffsets(px, py, pz, nx, ny, nz, start, count, depth, ox, oy, oz);
        }
    }

    /** 累加顶点所在四边形的不同法线。对于平面物品，仅保留垂直于物品平面的分量。 */
    private static void quadShellOffsets(float[] px, float[] py, float[] pz,
                                         float[] nx, float[] ny, float[] nz,
                                         int start, int count, float depth, int cardFace,
                                         float[] ox, float[] oy, float[] oz) {
        boolean card = cardFace >= 0;
        float ax = card ? nx[cardFace] : 0f;
        float ay = card ? ny[cardFace] : 0f;
        float az = card ? nz[cardFace] : 0f;
        int quadCount = count / 4;
        float[] countedX = new float[quadCount + 1];
        float[] countedY = new float[quadCount + 1];
        float[] countedZ = new float[quadCount + 1];
        for (int i = 0; i < count; i++) {
            int v = start + i;
            // 即使面已退化，顶点也应沿自身面的方向移动。
            countedX[0] = nx[v]; countedY[0] = ny[v]; countedZ[0] = nz[v];
            int counted = 1;
            float sx = nx[v], sy = ny[v], sz = nz[v];
            for (int q = 0; q < quadCount; q++) {
                int a = start + q * 4;
                float qx = nx[a], qy = ny[a], qz = nz[a];
                // 与当前面正好相反的面不属于应一同扩张的邻面。
                if (nx[v] * qx + ny[v] * qy + nz[v] * qz < -0.999f) continue;
                if (directionCounted(countedX, countedY, countedZ, counted, qx, qy, qz)) continue;
                if (!standsOnQuad(px, py, pz, a, px[v], py[v], pz[v], qx, qy, qz)) continue;
                countedX[counted] = qx; countedY[counted] = qy; countedZ[counted] = qz;
                counted++;
                sx += qx;
                sy += qy;
                sz += qz;
            }
            if (card) {
                float along = sx * ax + sy * ay + sz * az;
                sx = along * ax;
                sy = along * ay;
                sz = along * az;
            }
            ox[i] = sx * depth;
            oy[i] = sy * depth;
            oz[i] = sz * depth;
        }
    }

    /** 检查已累计方向中是否存在与指定方向夹角不足一度的法线。 */
    private static boolean directionCounted(float[] cx, float[] cy, float[] cz, int counted,
                                            float x, float y, float z) {
        for (int k = 0; k < counted; k++) {
            if (cx[k] * x + cy[k] * y + cz[k] * z > 0.999f) return true;
        }
        return false;
    }

    /** 按绕序和平面单位法线判断给定点是否落在由顶点 a 开始的矩形上。 */
    private static boolean standsOnQuad(float[] px, float[] py, float[] pz, int a,
                                        float x, float y, float z,
                                        float qx, float qy, float qz) {
        for (int corner = a; corner < a + 4; corner++) {
            if (Math.abs(px[corner] - x) <= SHELL_PLANE_EPSILON
                    && Math.abs(py[corner] - y) <= SHELL_PLANE_EPSILON
                    && Math.abs(pz[corner] - z) <= SHELL_PLANE_EPSILON) {
                return true;
            }
        }
        float dx = x - px[a], dy = y - py[a], dz = z - pz[a];
        if (Math.abs(dx * qx + dy * qy + dz * qz) > SHELL_PLANE_EPSILON) return false;
        float e1x = px[a + 1] - px[a], e1y = py[a + 1] - py[a], e1z = pz[a + 1] - pz[a];
        float e2x = px[a + 3] - px[a], e2y = py[a + 3] - py[a], e2z = pz[a + 3] - pz[a];
        float l1 = e1x * e1x + e1y * e1y + e1z * e1z;
        float l2 = e2x * e2x + e2y * e2y + e2z * e2z;
        if (l1 < 1.0e-12f || l2 < 1.0e-12f) return false;
        float s = (dx * e1x + dy * e1y + dz * e1z) / l1;
        float t = (dx * e2x + dy * e2y + dz * e2z) / l2;
        return s >= -SHELL_EXTENT_EPSILON && s <= 1.0f + SHELL_EXTENT_EPSILON
                && t >= -SHELL_EXTENT_EPSILON && t <= 1.0f + SHELL_EXTENT_EPSILON;
    }

    /** 对共享完全相同位置的顶点合并不同的法线方向。 */
    private static void sharedPositionShellOffsets(float[] px, float[] py, float[] pz,
                                                   float[] nx, float[] ny, float[] nz,
                                                   int start, int count, float depth,
                                                   float[] ox, float[] oy, float[] oz) {
        int[] order = new int[count];
        for (int i = 0; i < count; i++) order[i] = start + i;
        // 将负零归一为正零，使排序与后续相等比较一致。
        IntArrays.quickSort(order, 0, count, (IntComparator) (a, b) -> {
            int c = Float.compare(px[a] + 0f, px[b] + 0f);
            if (c == 0) c = Float.compare(py[a] + 0f, py[b] + 0f);
            if (c == 0) c = Float.compare(pz[a] + 0f, pz[b] + 0f);
            return c;
        });
        int runStart = 0;
        while (runStart < count) {
            int first = order[runStart];
            int runEnd = runStart + 1;
            while (runEnd < count && px[order[runEnd]] == px[first]
                    && py[order[runEnd]] == py[first] && pz[order[runEnd]] == pz[first]) {
                runEnd++;
            }
            for (int k = runStart; k < runEnd; k++) {
                int v = order[k];
                float sx = 0f, sy = 0f, sz = 0f;
                for (int j = runStart; j < runEnd; j++) {
                    int w = order[j];
                    if (normalCountedBefore(nx, ny, nz, order, runStart, j)) continue;
                    // 排除相反方向的法线，避免正反两面相互抵消。
                    if (nx[v] * nx[w] + ny[v] * ny[w] + nz[v] * nz[w] < -0.999f) continue;
                    sx += nx[w];
                    sy += ny[w];
                    sz += nz[w];
                }
                int o = v - start;
                ox[o] = sx * depth;
                oy[o] = sy * depth;
                oz[o] = sz * depth;
            }
            runStart = runEnd;
        }
    }

    /** 检查同一位置的较早顶点是否已贡献此法线。 */
    private static boolean normalCountedBefore(float[] nx, float[] ny, float[] nz,
                                               int[] order, int runStart, int k) {
        int v = order[k];
        for (int j = runStart; j < k; j++) {
            int w = order[j];
            if (nx[v] * nx[w] + ny[v] * ny[w] + nz[v] * nz[w] > 0.999f) return true;
        }
        return false;
    }
    /** 文字的每个四边形按绘制顺序沿法线递增偏移，使文字叠层保留先后关系。 */
    private static void textOffsets(float[] nx, float[] ny, float[] nz,
                                    int start, int count, int shellLayer,
                                    float[] ox, float[] oy, float[] oz) {
        for (int i = 0; i < count; i++) {
            int source = start + i;
            float depth = surfaceDepth(true, shellLayer, i >> 2);
            ox[i] = nx[source] * depth;
            oy[i] = ny[source] * depth;
            oz[i] = nz[source] * depth;
        }
    }

    private float[] shellOffsetX = new float[0];
    private float[] shellOffsetY = new float[0];
    private float[] shellOffsetZ = new float[0];

    /** 从连续的捕获顶点区间创建一个刚性部件表面。 */
    private RemixMeshSurface buildSurface(CapturedEntityGeometry consumer,
                                          int sourceStart,
                                          int vertCount,
                                          EntityTopology topology,
                                          boolean text,
                                          int shellLayer,
                                          RemixMaterial mat) {
        float[] cpx = consumer.getPx(), cpy = consumer.getPy(), cpz = consumer.getPz();
        float[] cnx = consumer.getNx(), cny = consumer.getNy(), cnz = consumer.getNz();
        float[] ctu = consumer.getTu(), ctv = consumer.getTv();
        int[] cColors = consumer.getColors();
        int[] boundsMin = consumer.getTexcoordBoundsMin();
        int[] boundsMax = consumer.getTexcoordBoundsMax();

        // 文字即使在基础层也需按绘制顺序错开，其他基础层保持原位。
        boolean offset = text || shellLayer > 0;
        if (offset) {
            if (shellOffsetX.length < vertCount) {
                shellOffsetX = new float[vertCount];
                shellOffsetY = new float[vertCount];
                shellOffsetZ = new float[vertCount];
            }
            if (text) {
                textOffsets(cnx, cny, cnz, sourceStart, vertCount, shellLayer,
                        shellOffsetX, shellOffsetY, shellOffsetZ);
            } else {
                shellOffsets(cpx, cpy, cpz, cnx, cny, cnz, sourceStart, vertCount,
                        surfaceDepth(false, shellLayer, 0), topology,
                        consumer.cardFaceOfPartStartingAt(sourceStart),
                        shellOffsetX, shellOffsetY, shellOffsetZ);
            }
        }

        // 直接按原生布局写入池化缓冲区，避免每个顶点构造一个含四个对象的 HardcodedVertex。
        ByteBuffer vertices = DirectBufferPool.acquire(vertCount * HardcodedVertex.STRIDE);
        for (int i = 0; i < vertCount; i++) {
            int source = sourceStart + i;
            RemixMeshSurface.putVertex(vertices,
                offset ? cpx[source] + shellOffsetX[i] : cpx[source],
                offset ? cpy[source] + shellOffsetY[i] : cpy[source],
                offset ? cpz[source] + shellOffsetZ[i] : cpz[source],
                cnx[source], cny[source], cnz[source],
                ctu[source], ctv[source],
                cColors[source],
                boundsMin[source], boundsMax[source]);
        }
        vertices.flip();

        int[] indices = buildIndices(vertCount, topology);
        return new RemixMeshSurface(mat)
                .setVertexData(vertices, vertCount)
                .setIndexDataFrom(indices, indices.length)
                .setFlags(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
    }

    /** 生成连续顶点的三角形索引。四边形从首顶点扇形展开；三角带每次前进一步，隔一个三角形交换前两个索引以保持绕序。 */
    static int[] buildIndices(int vertCount, EntityTopology topology) {
        if (topology == EntityTopology.TRIANGLE_STRIP) {
            int triangleCount = vertCount - 2;
            int[] indices = new int[triangleCount * 3];
            for (int t = 0; t < triangleCount; t++) {
                int bi = t * 3;
                boolean flipped = (t & 1) == 1;
                indices[bi] = flipped ? t + 1 : t;
                indices[bi + 1] = flipped ? t : t + 1;
                indices[bi + 2] = t + 2;
            }
            return indices;
        }

        int quadCount = vertCount / 4;
        int[] indices = new int[quadCount * 6];
        for (int q = 0; q < quadCount; q++) {
            int bv = q * 4, bi = q * 6;
            indices[bi]     = bv; indices[bi + 1] = bv + 2; indices[bi + 2] = bv + 1;
            indices[bi + 3] = bv; indices[bi + 4] = bv + 3; indices[bi + 5] = bv + 2;
        }
        return indices;
    }

    /** 按指定网格键构造网格并写入复用池。 */
    private RemixMesh createRigidMesh(RigidMeshKey meshKey,
                                      CapturedEntityGeometry consumer,
                                      int sourceStart,
                                      int vertexCount,
                                      EntityTextureKey textureId,
                                      EntitySurfaceMode surfaceMode,
                                      EntityTopology topology,
                                      int shellLayer) {
        RemixMesh mesh = createMesh(consumer, sourceStart, vertexCount,
                textureId, surfaceMode, topology, shellLayer);
        if (mesh != null) {
            rigidMeshPool.put(meshKey, new PooledMesh(mesh, frameIndex()));
        }
        return mesh;
    }

    /**
     * 为逐帧变化的部件构造临时网格，保留到 {@link #retireTransientMeshes()} 确认不再被实例引用。
     * 例如拴绳的条带会按生物与持有者的间距重新计算，信标光束的纹理坐标会随时间滚动。
     * 这类几何在动画期间几乎不会再次命中同一内容哈希，放入池中只会让旧缓冲区和加速结构
     * 一直占用内存，直至数千条记录撑满池。因此这些部件始终绕过网格池。
     */
    private RemixMesh createTransientMesh(CapturedEntityGeometry consumer,
                                          int sourceStart,
                                          int vertexCount,
                                          EntityTextureKey textureId,
                                          EntitySurfaceMode surfaceMode,
                                          EntityTopology topology,
                                          int shellLayer) {
        RemixMesh mesh = createMesh(consumer, sourceStart, vertexCount,
                textureId, surfaceMode, topology, shellLayer);
        if (mesh != null) {
            transientMeshes.add(mesh);
        }
        return mesh;
    }

    @SuppressWarnings("resource")
    private RemixMesh createMesh(CapturedEntityGeometry consumer,
                                 int sourceStart,
                                 int vertexCount,
                                 EntityTextureKey textureId,
                                 EntitySurfaceMode surfaceMode,
                                 EntityTopology topology,
                                 int shellLayer) {
        RemixMaterial material = materialCache.get(materialLookupKey.set(textureId, surfaceMode));
        if (material == null || material.isDeleted()) {
            EntityMaterialKey materialKey = new EntityMaterialKey(textureId, surfaceMode);
            ensureMaterial(materialKey);
            material = materialCache.get(materialLookupKey);
            if (material == null || material.isDeleted()) {
                noteMissingMaterial(materialKey);
                return null;
            }
        }
        return createMeshWithMaterial(
                consumer,
                sourceStart,
                vertexCount,
                textureId,
                topology,
                shellLayer,
                material);
    }

    private RemixMesh createMeshWithMaterial(
            CapturedEntityGeometry consumer,
            int sourceStart,
            int vertexCount,
            EntityTextureKey textureId,
            EntityTopology topology,
            int shellLayer,
            RemixMaterial material) {
        boolean strip = topology == EntityTopology.TRIANGLE_STRIP;
        boolean valid = strip
                ? vertexCount >= STRIP_MIN_VERTICES
                : vertexCount >= 4 && vertexCount % 4 == 0;
        if (!valid) {
            LOGGER.warn("Invalid entity mesh vertex count ({}) for {} {} shell layer {}",
                    vertexCount, textureId, topology, shellLayer);
            return null;
        }
        RemixMeshSurface surface = buildSurface(consumer, sourceStart, vertexCount,
                topology,
                textureSource.isGlyphPage(textureId),
                shellLayer,
                material);
        try {
            RemixMesh mesh = new RemixMesh(new RemixMeshSurface[]{surface});
            try (PerformanceTimer.ProfileScopeHandle createScope =
                         PerformanceTimer.beginProfileScope("Entity createRigidMesh")) {
                createScope.vertexCount(vertexCount).surfaceCount(1);
                RemixMeshStore.get().create(mesh);
            }
            lastMeshCreateCount++;
            LOGGER.debug("Created entity mesh for {} {} ({} verts, shell layer {})",
                    textureId, topology, vertexCount, shellLayer);
            return mesh;
        } catch (RemixException e) {
            LOGGER.error("Failed to create entity mesh for {} {}: {}",
                    textureId, topology, e.getMessage());
            return null;
        }
    }

    private void evictColdRigidMeshesIfNeeded() {
        if (rigidMeshPool.size() <= MAX_MESH_CACHE_ENTRIES) return;

        int evicted = 0;
        Iterator<Map.Entry<RigidMeshKey, PooledMesh>> it = rigidMeshPool.entrySet().iterator();
        while (rigidMeshPool.size() > MAX_MESH_CACHE_ENTRIES && it.hasNext()) {
            PooledMesh entry = it.next().getValue();
            if (entry.lastUsedFrame == frameIndex()) continue;

            it.remove();
            if (entry.mesh != null && !entry.mesh.isDeletedFast()) entry.mesh.destroy();
            evicted++;
        }

        if (evicted > 0) {
            LOGGER.debug("Evicted {} pooled rigid entity meshes ({} remain)",
                    evicted, rigidMeshPool.size());
        }
    }

    // 材质构造。

    /** 记录因缺少材质而跳过的图层。仅在该键持续缺失超过规定时限后报告一次。 */
    private void noteMissingMaterial(EntityMaterialKey materialKey) {
        if (warnedMissingMaterials.contains(materialKey)) return;
        long frame = frameIndex();
        Long since = missingMaterialSince.putIfAbsent(materialKey, frame);
        if (since != null && frame - since >= MISSING_MATERIAL_WARN_FRAMES) {
            warnedMissingMaterials.add(materialKey);
            LOGGER.warn("Entity layers using {} ({}) have been dropped for {} frames: no material "
                    + "could be created, so those layers are missing from the scene",
                    materialKey.textureId(), materialKey.surfaceMode(), frame - since);
        }
    }

    /** 缓存新建材质并清除该键的缺失记录。 */
    private void cacheMaterial(EntityMaterialKey materialKey, RemixMaterial material) {
        if (material == null) return;
        materialCache.put(materialKey, material);
        missingMaterialSince.remove(materialKey);
    }

    private void ensureMaterial(EntityMaterialKey materialKey) {
        if (materialKey == null || materialKey.textureId() == null) return;
        RemixMaterial cached = materialCache.get(materialKey);
        if (cached != null && !cached.isDeleted()) return;
        if (cached != null) materialCache.remove(materialKey);
        EntityTextureKey textureId = materialKey.textureId();

        // 物品实体借用已有方块图集及其 LabPBR 材质。
        if (BLOCK_ATLAS_TEXTURE.equals(textureId)) {
            BlockTextureManager btm = BlockTextureManager.get();
            if (btm == null || !btm.isInitialized()) return;
            // 材质按表面类型独立缓存，防止同一物品切换视角后复用错误的透射测量距离。
            RemixMaterial material = switch (materialKey.surfaceMode()) {
                case DOUSED -> dousedAtlasMaterial(btm);
                case VIEW_MODEL_STAINED_GLASS -> btm.getViewModelStainedGlassMaterial();
                default -> btm.getAtlasMaterial(atlasLayerType(materialKey.surfaceMode()));
            };
            cacheMaterial(materialKey, material);
            return;
        }

        // 手持火焰使用粒子管线的同一材质，以匹配放置火把。图集尚未拼接时延迟到下一帧重试。
        if (PARTICLE_ATLAS_ID.equals(textureId)) {
            if (!particleAtlasManager.isInitialized()) particleAtlasManager.initialize();
            cacheMaterial(materialKey, particleAtlasManager.getMaterial());
            return;
        }

        if (failedTextures.contains(textureId)) return;

        try {
            EntityTextureSet textures = textureSets.get(textureId);
            if (textures == null) {
                textures = UNTEXTURED_LAYER_TEXTURE.equals(textureId)
                        ? createUntexturedTextureSet()
                        : isEndPortalSurfaceTexture(textureId)
                        ? createEndPortalTextureSet(textureId)
                        : isAtlasTexture(textureId)
                        ? tryCreateAtlasTextureSet(textureId)
                        : tryCreateTextureSet(textureId);
                if (textures == null) return;
                textureSets.put(textureId, textures);
            }

            RemixMaterial material = createMaterial(materialKey, textures);
            cacheMaterial(materialKey, material);
        } catch (Exception e) {
            LOGGER.error("Failed to create material for {}: {}", textureId, e.getMessage(), e);
        }
    }

    /** 无纹理层由顶点色决定外观，只需一个白色底图纹素。 */
    private EntityTextureSet createUntexturedTextureSet() {
        EntityTextureSet textures = new EntityTextureSet();
        try {
            populateTextureSet(textures, UNTEXTURED_LAYER_TEXTURE.toString(),
                    UNTEXTURED_WHITE_PIXEL.clone(), 1, 1, null, null, null);
        } catch (RuntimeException e) {
            textures.destroy();
            throw e;
        }
        if (textures.albedo == null) {
            textures.destroy();
            return null;
        }
        return textures;
    }

    /** 末地传送门与折跃门采用平台烘焙的图块作为纯自发光纹理，底色为单个黑色纹素。完全粗糙的金属响应可消除灰白介质反光。 */
    private EntityTextureSet createEndPortalTextureSet(EntityTextureKey textureId) {
        EntityTextureSource.EndPortalEmissive emissive;
        try {
            emissive = textureSource.pollEndPortalEmissive(textureId);
        } catch (IllegalStateException e) {
            failedTextures.add(textureId);
            throw e;
        }
        if (emissive == null) return null;

        EntityTextureSet textures = new EntityTextureSet();
        String textureName = textureId.toString();
        try {
            textures.albedo = uploadAndOwn(textures, "entity_a_" + textureName,
                    END_PORTAL_BLACK_PIXEL.clone(), 1, 1,
                    TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
            textures.emissive = uploadAndOwn(textures, "entity_e_" + textureName, emissive.rgba,
                    emissive.tileSize, emissive.tileSize,
                    TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
        } catch (RuntimeException e) {
            textures.destroy();
            throw e;
        }
        if (textures.albedo == null || textures.emissive == null) {
            textures.destroy();
            return null;
        }
        textures.emissiveIntensity = emissive.emissiveIntensity;
        textures.roughnessConstant = 1.0f;
        textures.metallicConstant = 1.0f;
        return textures;
    }

    private EntityTextureSet tryCreateTextureSet(EntityTextureKey textureId) throws Exception {
        // 查找静态资源可能遍历所有目录型资源包。缓存静态查找失败结果，但仍继续查询动态皮肤缓存。
        EntityTextureSource.TextureSnapshot sourceTexture = resourceMissing.contains(textureId)
                ? null
                : textureSource.loadTexture(textureId);
        if (sourceTexture == null) {
            resourceMissing.add(textureId);
        }

        int width, height;
        byte[] pixels;
        EntityTextureSource.DynamicTextureSnapshot dynamic = null;
        if (sourceTexture != null) {
            width = sourceTexture.width;
            height = sourceTexture.height;
            pixels = sourceTexture.albedoRgba;
        } else {
            // 下载皮肤上传前继续使用默认材质，缓存就绪后的后续帧自动切换。
            dynamic = textureSource.dynamicTexture(textureId);
            if (dynamic == null) {
                return null;
            }
            width = dynamic.width;
            height = dynamic.height;
            pixels = Arrays.copyOf(dynamic.rgba, dynamic.rgba.length);
        }

        EntityTextureSet textures = new EntityTextureSet();
        try {
            populateTextureSet(textures, textureId.toString(), pixels, width, height,
                    sourceTexture == null ? null : sourceTexture.normal,
                    sourceTexture == null ? null : sourceTexture.specular,
                    sourceTexture == null ? null : sourceTexture.subsurfaceAlbedo);
        } catch (RuntimeException e) {
            textures.destroy();
            throw e;
        } finally {
            if (sourceTexture != null) sourceTexture.close();
        }

        if (textures.albedo == null) {
            textures.destroy();
            return null;
        }
        if (dynamic != null && dynamic.version > 0L) {
            dynamicTextureVersions.put(textureId, dynamic.version);
            dynamicTextureSizes.put(textureId, new TextureSize(width, height));
        }
        return textures;
    }

    /** 预热阶段创建较大的床方块实体图集，避免床首次进入画面时阻塞。 */
    public boolean preloadLargeBlockEntityAtlases() {
        ensureMaterial(BEDS_ATLAS_MATERIAL_KEY);
        return hasLiveLargeBlockEntityAtlasMaterial();
    }

    /** 检查预加载的床图集材质是否仍在缓存中且可用。 */
    public boolean hasLiveLargeBlockEntityAtlasMaterial() {
        RemixMaterial material = materialCache.get(BEDS_ATLAS_MATERIAL_KEY);
        return material != null && !material.isDeleted();
    }

    static boolean needsVertexColorBlend(EntityTextureKey textureId) {
        return BANNER_PATTERNS_ATLAS_TEXTURE.equals(textureId)
                || SHIELD_PATTERNS_ATLAS_TEXTURE.equals(textureId)
                || isPatternTexture(textureId, "textures/entity/banner/")
                || isPatternTexture(textureId, "textures/entity/shield/");
    }

    private static boolean isPatternTexture(EntityTextureKey textureId, String pathPrefix) {
        return "minecraft".equals(textureId.namespace())
                && textureId.path().startsWith(pathPrefix)
                && textureId.path().endsWith(".png");
    }

    private static boolean isAtlasTexture(EntityTextureKey id) {
        return id.path().startsWith("textures/atlas/")
                && id.path().endsWith(".png");
    }

    private static boolean isEndPortalSurfaceTexture(EntityTextureKey id) {
        return END_PORTAL_SURFACE_TEXTURE.equals(id) || END_GATEWAY_SURFACE_TEXTURE.equals(id);
    }

    /** 判断材质是否仅借用而由其他管理器持有。方块和粒子图集各自由所属管理器释放。 */
    private static boolean isBorrowedAtlasMaterial(EntityTextureKey textureId) {
        return BLOCK_ATLAS_TEXTURE.equals(textureId)
                || PARTICLE_ATLAS_ID.equals(textureId);
    }

    /** 为运行时拼接的实体图集建立并行的 LabPBR 纹理。 */
    private EntityTextureSet tryCreateAtlasTextureSet(EntityTextureKey textureId) {
        if (failedTextures.contains(textureId)) return null;
        EntityTextureSource.AtlasSnapshot atlas = textureSource.loadAtlas(textureId);
        if (atlas == null) {
            failedTextures.add(textureId);
            return null;
        }
        try {
            int w = atlas.width;
            int h = atlas.height;
            byte[] pixels = atlas.albedoRgba;
            int pixelCount = w * h;
            byte[] normalData = new byte[pixelCount * 4];
            byte[] heightData = new byte[pixelCount];
            byte[] roughData = new byte[pixelCount];
            byte[] metalData = new byte[pixelCount];
            byte[] emissiveData = new byte[pixelCount * 4];
            byte[] sssData = new byte[pixelCount * 4];
            byte[] sssAlbedoData = LabPBRConverter.createSingleScatteringAlbedoFallback(pixels);
            Arrays.fill(heightData, (byte) 255);
            Arrays.fill(roughData, (byte) 180);
            fillFlatNormals(normalData);

            boolean hasNormal = false;
            boolean hasSpecular = false;
            boolean hasEmissive = false;
            boolean hasSss = false;
            for (EntityTextureSource.SpriteSnapshot sprite : atlas.sprites) {
                int x = sprite.x;
                int y = sprite.y;
                int spriteW = sprite.width;
                int spriteH = sprite.height;
                    if (sprite.normal != null) {
                        LabPBRConverter.PixelImage image = sprite.normal;
                        LabPBRConverter.blitNormal(normalData, w, image, x, y, spriteW, spriteH);
                        LabPBRConverter.blitHeight(heightData, w, image, x, y, spriteW, spriteH);
                        LabPBRConverter.applyAO(pixels, w, image, x, y, spriteW, spriteH);
                        LabPBRConverter.applyAO(sssAlbedoData, w, image, x, y, spriteW, spriteH);
                        hasNormal = true;
                    }
                    if (sprite.specular != null) {
                        LabPBRConverter.PixelImage image = sprite.specular;
                        LabPBRConverter.blitRoughness(roughData, w, image, x, y, spriteW, spriteH);
                        LabPBRConverter.blitMetallic(metalData, w, image, x, y, spriteW, spriteH);
                        hasSpecular = true;
                        if (LabPBRConverter.hasEmissiveData(image)) {
                            LabPBRConverter.blitEmissive(emissiveData, w, pixels, image,
                                    x, y, spriteW, spriteH, 0f);
                            hasEmissive = true;
                        }
                        if (LabPBRConverter.hasSSSData(image)) {
                            LabPBRConverter.blitSSS(sssData, w, image, x, y, spriteW, spriteH);
                            hasSss = true;
                        }
                    }
                    if (sprite.subsurfaceAlbedo != null) {
                        LabPBRConverter.blitSingleScatteringAlbedo(
                                sssAlbedoData, w, sprite.subsurfaceAlbedo,
                                x, y, spriteW, spriteH);
                    }
            }

            EntityTextureSet textures = new EntityTextureSet();
            String name = "atlas_" + textureId;
            textures.albedo = uploadAndOwn(textures, name + "_a", pixels, w, h,
                    TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
            if (textures.albedo == null) {
                textures.destroy();
                failedTextures.add(textureId);
                return null;
            }
            if (hasNormal) {
                textures.normal = uploadAndOwn(textures, name + "_n", normalData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.NORMAL_DX);
                textures.height = uploadAndOwn(textures, name + "_h", heightData, w, h,
                        TextureFormat.R8_UNORM, TexturePurpose.HEIGHTMAP);
            }
            if (hasSpecular) {
                textures.roughness = uploadAndOwn(textures, name + "_r", roughData, w, h,
                        TextureFormat.R8_UNORM, TexturePurpose.DATA);
                textures.metallic = uploadAndOwn(textures, name + "_m", metalData, w, h,
                        TextureFormat.R8_UNORM, TexturePurpose.DATA);
            }
            if (hasEmissive) {
                textures.emissive = uploadAndOwn(textures, name + "_e", emissiveData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
            }
            if (hasSss) {
                textures.sssThickness = uploadAndOwn(textures, name + "_sss", sssData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
                textures.sssAlbedo = uploadAndOwn(textures, name + "_ssa", sssAlbedoData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
            }
            textures.hasPBR = hasNormal || hasSpecular || hasSss;
            LOGGER.info("Created entity atlas textures for {} ({}x{}, {} sprites, LabPBR={})",
                    textureId, w, h, atlas.sprites.size(), textures.hasPBR);
            return textures;
        } catch (Exception e) {
            LOGGER.error("Failed to create atlas textures for {}: {}", textureId, e.getMessage(), e);
            failedTextures.add(textureId);
            return null;
        } finally {
            atlas.close();
        }
    }

    public static void onAtlasUploaded(EntityTextureKey atlasId) {
        RemixEntitySubmitter submitter = activeSubmitter;
        if (submitter != null) {
            submitter.refreshUploadedAtlas(atlasId);
        }
    }

    private void refreshUploadedAtlas(EntityTextureKey atlasId) {
        if (!isAtlasTexture(atlasId)) return;
        failedTextures.remove(atlasId);
        if (textureSets.containsKey(atlasId) || isBorrowedAtlasMaterial(atlasId)) {
            // 重建整个纹理集，避免只替换底色后环境遮蔽、自发光和并行图集不同步。借用材质由其所有者重建，此处仍须移除已绑定的网格。
            invalidateMaterialTexture(atlasId);
        }
    }

    private void refreshDynamicTexture(EntityTextureKey textureId) {
        EntityTextureSource.DynamicTextureSnapshot pixels =
                textureSource.dynamicTexture(textureId);
        if (pixels == null || pixels.version <= 0L) return;

        Long appliedVersion = dynamicTextureVersions.get(textureId);
        if (appliedVersion != null && appliedVersion >= pixels.version) return;

        EntityTextureSet textures = textureSets.get(textureId);
        if (textures == null || textures.albedo == null || textures.albedo.isDeleted()) return;

        if (textures.hasPBR) {
            // 环境遮蔽和自发光都依赖底色，需要重建完整纹理集。
            invalidateMaterialTexture(textureId);
            return;
        }

        TextureSize oldSize = dynamicTextureSizes.get(textureId);
        if (oldSize == null || oldSize.width != pixels.width || oldSize.height != pixels.height) {
            invalidateMaterialTexture(textureId);
            return;
        }

        try {
            updateTextureFromMemory(textures.albedo, pixels.rgba, pixels.width, pixels.height);

            dynamicTextureVersions.put(textureId, pixels.version);
            dynamicTextureSizes.put(textureId, new TextureSize(pixels.width, pixels.height));
        } catch (Exception e) {
            LOGGER.warn("Failed to update dynamic texture {} after Minecraft upload; recreating on next use: {}",
                    textureId, e.getMessage());
            invalidateMaterialTexture(textureId);
        }
    }

    private void updateTextureFromMemory(RemixTexture texture, byte[] pixels, int width, int height) {
        ByteBuffer pixelData = DirectBufferPool.acquire(pixels.length);
        try {
            pixelData.put(pixels).flip();

            TexturePatch patch = new TexturePatch();
            patch.dstX = 0;
            patch.dstY = 0;
            patch.width = width;
            patch.height = height;
            patch.pixelData = pixelData;
            patch.rowPitch = width * 4;
            patch.format = TextureFormat.RGBA8_UNORM;

            TextureBatchEntry entry = new TextureBatchEntry();
            entry.handle = texture.getHandle();
            entry.patches = new TexturePatch[] { patch };

            TexturePatchInfo info = new TexturePatchInfo();
            info.entries = new TextureBatchEntry[] { entry };
            api.updateTextureFromMemory(info);
        } finally {
            DirectBufferPool.release(pixelData);
        }
    }

    private void invalidateMaterialTexture(EntityTextureKey textureId) {
        invalidateMeshesForTexture(textureId);
        Iterator<Map.Entry<EntityMaterialKey, RemixMaterial>> materials = materialCache.entrySet().iterator();
        while (materials.hasNext()) {
            Map.Entry<EntityMaterialKey, RemixMaterial> entry = materials.next();
            if (!textureId.equals(entry.getKey().textureId())) continue;
            RemixMaterial material = entry.getValue();
            materials.remove();
            if (!isBorrowedAtlasMaterial(textureId) && material != null && !material.isDeleted()) {
                material.destroy();
            }
        }
        EntityTextureSet textures = textureSets.remove(textureId);
        if (textures != null) textures.destroy();
        dynamicTextureSizes.remove(textureId);
        dynamicTextureVersions.remove(textureId);
        failedTextures.remove(textureId);
    }

    private void invalidateMeshesForTexture(EntityTextureKey textureId) {
        retainedEntityParts.discardIf(
                part -> textureId.equals(part.meshKey.texId()),
                RemixEntitySubmitter::destroyRetainedPart);

        Iterator<Map.Entry<RigidMeshKey, PooledMesh>> rigidIt = rigidMeshPool.entrySet().iterator();
        while (rigidIt.hasNext()) {
            Map.Entry<RigidMeshKey, PooledMesh> entry = rigidIt.next();
            if (!textureId.equals(entry.getKey().texId())) continue;

            RemixMesh mesh = entry.getValue().mesh;
            rigidIt.remove();
            if (mesh != null && !mesh.isDeletedFast()) mesh.destroy();
        }

    }

    private static final class TextureSize {
        final int width;
        final int height;

        TextureSize(int width, int height) {
            this.width = width;
            this.height = height;
        }
    }

    static EntityTextureKey deriveLabPBRSpriteId(EntityTextureKey textureId) {
        String path = textureId.path();
        if (path.startsWith("textures/") && path.endsWith(".png")) {
            return EntityTextureKey.of(textureId.namespace(),
                    path.substring("textures/".length(), path.length() - ".png".length()));
        }
        // 下载皮肤使用内容哈希作为资源名，资源包可按相同哈希提供对应的法线、高光及次表面纹理。
        if (path.startsWith("skins/") && path.length() > "skins/".length()) {
            return textureId;
        }
        return null;
    }

    private void populateTextureSet(EntityTextureSet textures, String textureName,
                                    byte[] albedoRGBA, int w, int h,
                                    LabPBRConverter.PixelImage nImg,
                                    LabPBRConverter.PixelImage sImg,
                                    LabPBRConverter.PixelImage sssImg) {
        if (nImg != null) {
            LabPBRConverter.applyAO(
                    albedoRGBA, w, nImg, 0, 0, w, h);
        }
        textures.albedo = uploadAndOwn(textures, "entity_a_" + textureName, albedoRGBA, w, h,
                TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
        if (textures.albedo == null) return;

        if (nImg != null) {
            byte[] normalData = new byte[w * h * 4];
            byte[] heightData = new byte[w * h];
            LabPBRConverter.PixelImage image = nImg;
            LabPBRConverter.blitNormal(normalData, w, image, 0, 0, w, h);
            LabPBRConverter.blitHeight(heightData, w, image, 0, 0, w, h);
            textures.normal = uploadAndOwn(textures, "entity_n_" + textureName, normalData, w, h,
                    TextureFormat.RGBA8_UNORM, TexturePurpose.NORMAL_DX);
            textures.height = uploadAndOwn(textures, "entity_h_" + textureName, heightData, w, h,
                    TextureFormat.R8_UNORM, TexturePurpose.HEIGHTMAP);
            textures.hasPBR = true;
        }
        if (sImg != null) {
            byte[] roughData = new byte[w * h];
            byte[] metalData = new byte[w * h];
            byte[] sssData   = new byte[w * h * 4];
            byte[] emissData = new byte[w * h * 4];
            LabPBRConverter.PixelImage image = sImg;
            LabPBRConverter.blitRoughness(roughData, w, image, 0, 0, w, h);
            LabPBRConverter.blitMetallic(metalData, w, image, 0, 0, w, h);
            LabPBRConverter.blitSSS(sssData, w, image, 0, 0, w, h);
            textures.roughness = uploadAndOwn(textures, "entity_r_" + textureName, roughData, w, h,
                    TextureFormat.R8_UNORM, TexturePurpose.DATA);
            textures.metallic = uploadAndOwn(textures, "entity_m_" + textureName, metalData, w, h,
                    TextureFormat.R8_UNORM, TexturePurpose.DATA);
            if (LabPBRConverter.hasEmissiveData(image)) {
                LabPBRConverter.blitEmissive(
                        emissData, w, albedoRGBA, image, 0, 0, w, h, 0f);
                textures.emissive = uploadAndOwn(textures, "entity_e_" + textureName, emissData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR);
            }

            if (LabPBRConverter.hasSSSData(image)) {
                textures.sssThickness = uploadAndOwn(textures, "entity_sss_" + textureName,
                        sssData, w, h,
                        TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
            }
            textures.hasPBR = true;
        }
        // _sss 仅决定次表面散射颜色。是否启用由 _s 的蓝色通道控制，不能仅凭颜色纹理让整个实体参与散射。
        if (sssImg != null && textures.sssThickness != null) {
            byte[] sssAlbedoData = new byte[w * h * 4];
            LabPBRConverter.blitSingleScatteringAlbedo(
                    sssAlbedoData, w, sssImg, 0, 0, w, h);
            textures.sssAlbedo = uploadAndOwn(textures, "entity_ssa_" + textureName,
                    sssAlbedoData, w, h, TextureFormat.RGBA8_UNORM, TexturePurpose.DATA);
            textures.hasPBR = true;
        }
    }

    private RemixMaterial createMaterial(EntityMaterialKey key, EntityTextureSet textures) {
        MaterialInfoOpaqueEXT.Builder opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(textures.roughness != null ? 1f : textures.roughnessConstant)
                .metallicConstant(textures.metallic != null ? 1f : textures.metallicConstant);

        switch (key.surfaceMode()) {
            case OPAQUE:
                break;
            case CUTOUT:
            case EMISSIVE_CUTOUT:
                opaque.alphaTestType(4)
                        .alphaReferenceValue(cutoutAlphaReferenceValue(
                                key.textureId(), textureSource.isGlyphPage(key.textureId())));
                break;
            case TRANSLUCENT:
                opaque.blendEnabled(true)
                        .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
                break;
            case EMISSIVE:
                opaque.blendEnabled(true)
                        .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE);
                break;
            default:
                break;
        }
        if (MAP_DECORATIONS_ATLAS_TEXTURE.equals(key.textureId())
                && key.surfaceMode() == EntitySurfaceMode.CUTOUT) {
            // 运行时只在开启混合时识别贴花分类。半覆盖阈值仍能剔除地图标记图集中的空白像素。
            opaque.blendEnabled(true).blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        }
        if (needsVertexColorBlend(key.textureId())) {
            // 旗帜底面与图案共用图集材质。具体表面的混合与不透明行为由实例状态决定。
            opaque.useDrawCallAlphaState(true);
        }
        if (textures.roughness != null) opaque.roughnessTexture(textures.roughness.getHandle());
        if (textures.metallic != null) opaque.metallicTexture(textures.metallic.getHandle());
        if (textures.height != null) {
            opaque.heightTexture(textures.height.getHandle()).displaceIn(POM_DISPLACE_IN);
        }
        boolean hasSubsurface = shouldAttachSubsurface(
                textures.sssThickness != null, key.surfaceMode());
        boolean diffusionProfile = hasSubsurface && shouldUseDiffusionProfile(key.surfaceMode());
        if (hasSubsurface) {
            opaque.subsurfaceExt(buildSubsurface(textures, diffusionProfile));
        }

        MaterialInfo.Builder materialBuilder = MaterialInfo.builder()
                .albedoTexture(textures.albedo.getHandle()).filterMode(0);
        if (textures.normal != null) materialBuilder.normalTexture(textures.normal.getHandle());
        RemixTexture emissive = key.surfaceMode() == EntitySurfaceMode.EMISSIVE
                || key.surfaceMode() == EntitySurfaceMode.EMISSIVE_CUTOUT
                ? textures.albedo : textures.emissive;
        if (emissive != null) {
            materialBuilder.emissiveTexture(emissive.getHandle())
                    .emissiveIntensity(textures.emissiveIntensity);
        }

        MaterialInfo info = materialBuilder.opaqueExt(opaque.build()).build();
        RemixMaterial material = new RemixMaterial(info, textures.ownedTextures, null);
        RemixMaterialStore.get().create(material);
        LOGGER.info("Created entity material {} (mode={}, LabPBR={}, normal={}, height={}, "
                        + "specular={}, emissive={}, sss={}, sssProfile={})",
                key.textureId(), key.surfaceMode(), textures.hasPBR,
                textures.normal != null, textures.height != null,
                textures.roughness != null || textures.metallic != null,
                emissive != null, hasSubsurface,
                hasSubsurface ? (diffusionProfile ? "diffusion" : "thin") : "none");
        return material;
    }

    static boolean shouldAttachSubsurface(boolean hasSssMask,
                                          EntitySurfaceMode surfaceMode) {
        return hasSssMask
                && surfaceMode != EntitySurfaceMode.TRANSLUCENT
                && surfaceMode != EntitySurfaceMode.EMISSIVE
                && surfaceMode != EntitySurfaceMode.EMISSIVE_CUTOUT;
    }

    static boolean shouldUseDiffusionProfile(EntitySurfaceMode surfaceMode) {
        // 实体裁切层常用于封闭角色模型和透明叠层，不能据此认为材质是薄片。保留透明度测试，同时对实心和裁切层使用实体扩散模型。
        return surfaceMode == EntitySurfaceMode.OPAQUE
                || surfaceMode == EntitySurfaceMode.CUTOUT;
    }

    private static MaterialInfoOpaqueSubsurfaceEXT buildSubsurface(EntityTextureSet textures,
                                                                    boolean diffusionProfile) {
        MaterialInfoOpaqueSubsurfaceEXT.Builder builder = MaterialInfoOpaqueSubsurfaceEXT.builder()
                .transmittanceTexture(textures.albedo.getHandle());
        if (diffusionProfile) {
            // 与地形扩散材质一致，有 _sss 时将其用作 RGB 半径纹理，否则使用底色。
            RemixTexture radiusTexture = textures.sssAlbedo != null
                    ? textures.sssAlbedo : textures.albedo;
            builder.diffusionProfile(true).radiusTexture(radiusTexture.getHandle())
                    .radiusScale(LabPBRConverter.DIFFUSION_SSS_RADIUS_SCALE)
                    .maxSampleRadius(LabPBRConverter.DIFFUSION_SSS_MAX_SAMPLE_RADIUS);
        } else {
            builder.diffusionProfile(false)
                    .singleScatteringAlbedo(0.5f, 0.5f, 0.5f)
                    .measurementDistance(THIN_SSS_MEASUREMENT_DISTANCE)
                    .volumetricAnisotropy(0.0f);
            if (textures.sssThickness != null) {
                builder.thicknessTexture(textures.sssThickness.getHandle());
            }
            if (textures.sssAlbedo != null) {
                builder.singleScatteringAlbedoTexture(textures.sssAlbedo.getHandle());
            }
        }
        return builder.build();
    }

    private RemixTexture uploadAndOwn(EntityTextureSet textures, String name, byte[] data,
                                      int width, int height, int format, int purpose) {
        RemixTexture texture = uploadPixels(name, data, width, height, format, purpose);
        textures.own(texture);
        return texture;
    }

    private static void fillFlatNormals(byte[] data) {
        for (int i = 0; i < data.length; i += 4) {
            data[i] = (byte) 128;
            data[i + 1] = (byte) 128;
            data[i + 2] = (byte) 255;
            data[i + 3] = (byte) 255;
        }
    }

    private RemixTexture uploadPixels(String name, byte[] data, int w, int h, int format, int purpose) {
        ByteBuffer buf = DirectBufferPool.acquire(data.length);
        buf.put(data).flip();
        try {
            RemixTexture tex = new RemixTexture(w, h, format, purpose, buf);
            return RemixTextureStore.get().create(tex);
        } catch (RemixException e) {
            LOGGER.error("Failed to upload texture {}: {}", name, e.getMessage());
            return null;
        }
    }

    private Transform buildWorldTransform(double x, double y, double z) {
        reusableWorldTransform.setTranslation(
                renderOrigin.relativeX(x), renderOrigin.relativeY(y), renderOrigin.relativeZ(z));
        return reusableWorldTransform;
    }

    /** 合并实体视图模型根变换与原版长方体支点矩阵。两者均为按行排列的 3×4 仿射矩阵。没有捕获支点的顶点已处于根变换下。 */
    static void composeRigidTransform(Transform root,
                                      float[] transformData,
                                      int transformCount,
                                      int transformIndex,
                                      Transform out) {
        float[] r = root.matrix;
        float r0 = r[0], r1 = r[1], r2 = r[2], r3 = r[3];
        float r4 = r[4], r5 = r[5], r6 = r[6], r7 = r[7];
        float r8 = r[8], r9 = r[9], r10 = r[10], r11 = r[11];

        if (transformIndex < 0 || transformIndex >= transformCount
                || transformData == null || (transformIndex + 1) * 12 > transformData.length) {
            float[] dst = out.matrix;
            dst[0] = r0; dst[1] = r1; dst[2] = r2; dst[3] = r3;
            dst[4] = r4; dst[5] = r5; dst[6] = r6; dst[7] = r7;
            dst[8] = r8; dst[9] = r9; dst[10] = r10; dst[11] = r11;
            return;
        }

        int b = transformIndex * 12;
        float b0 = transformData[b], b1 = transformData[b + 1];
        float b2 = transformData[b + 2], b3 = transformData[b + 3];
        float b4 = transformData[b + 4], b5 = transformData[b + 5];
        float b6 = transformData[b + 6], b7 = transformData[b + 7];
        float b8 = transformData[b + 8], b9 = transformData[b + 9];
        float b10 = transformData[b + 10], b11 = transformData[b + 11];

        float[] dst = out.matrix;
        dst[0] = r0 * b0 + r1 * b4 + r2 * b8;
        dst[1] = r0 * b1 + r1 * b5 + r2 * b9;
        dst[2] = r0 * b2 + r1 * b6 + r2 * b10;
        dst[3] = r0 * b3 + r1 * b7 + r2 * b11 + r3;
        dst[4] = r4 * b0 + r5 * b4 + r6 * b8;
        dst[5] = r4 * b1 + r5 * b5 + r6 * b9;
        dst[6] = r4 * b2 + r5 * b6 + r6 * b10;
        dst[7] = r4 * b3 + r5 * b7 + r6 * b11 + r7;
        dst[8] = r8 * b0 + r9 * b4 + r10 * b8;
        dst[9] = r8 * b1 + r9 * b5 + r10 * b9;
        dst[10] = r8 * b2 + r9 * b6 + r10 * b10;
        dst[11] = r8 * b3 + r9 * b7 + r10 * b11 + r11;
    }

    /** 使所有从资源生成的对象失效，保留已下载的皮肤像素。 */
    public void reloadMaterials() {
        retainedEntityParts.clear(RemixEntitySubmitter::destroyRetainedPart);
        frameOpen = false;
        clearBeaconLensAssets();
        clearDousedAtlasMaterial();

        for (PooledMesh pooled : rigidMeshPool.values()) {
            if (!pooled.mesh.isDeletedFast()) pooled.mesh.destroy();
        }
        rigidMeshPool.clear();
        destroyMeshes(previousTransientMeshes);
        destroyMeshes(transientMeshes);

        for (Map.Entry<EntityMaterialKey, RemixMaterial> e : materialCache.entrySet()) {
            if (!isBorrowedAtlasMaterial(e.getKey().textureId())) {
                RemixMaterial mat = e.getValue();
                if (!mat.isDeleted()) mat.destroy();
            }
        }
        materialCache.clear();

        for (EntityTextureSet textures : textureSets.values()) textures.destroy();
        textureSets.clear();
        dynamicTextureSizes.clear();
        dynamicTextureVersions.clear();
        failedTextures.clear();
        resourceMissing.clear();
        missingMaterialSince.clear();
        warnedMissingMaterials.clear();
        textureSource.invalidateResources();
    }

    public void clear() {
        reloadMaterials();
        textureSource.clear();
    }

    public void close() {
        clear();
        if (activeSubmitter == this) {
            activeSubmitter = null;
        }
    }
}
