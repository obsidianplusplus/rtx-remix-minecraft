/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.core.terrain.TerrainMaterialSet;
import com.nvidia.rtxremix.core.terrain.TerrainRenderLayer;
import com.nvidia.rtxremix.core.terrain.TerrainTexturePolicy;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.light.LightEntry;
import com.nvidia.rtxremix.minecraft.light.LightPower;
import com.nvidia.rtxremix.minecraft.light.LightPowerPolicy;
import com.nvidia.rtxremix.minecraft.mixin.AtlasAccessor;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.terrain.capture.BlockDataQueue;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.level.chunk.LevelChunk;

/** 将 26.4.1 的区段快照和世界生命周期接入共享地形管线，原版仍负责可见性、编译和绘制。 */
public final class TerrainCapture26 implements ChunkManager.Host, AutoCloseable {
    private static final int RECAPTURE_PER_FRAME = 8;
    private static volatile TerrainCapture26 active;

    private final RemixAPI api;
    private final TerrainMaterialSet materials;
    private final ChunkManager chunks;
    private final PerformanceTimer timer = new PerformanceTimer();
    private final int generate = timer.registerSection("Chunk.Gen");
    private final int draw = timer.registerSection("Chunk.Draw");
    private final LongArrayFIFOQueue recapture = new LongArrayFIFOQueue();
    private ClientLevel world;
    private TerrainTexturePolicy textureSnapshot;
    private long epoch;
    private boolean closed;

    public TerrainCapture26(RemixAPI api, RenderOrigin origin, TerrainMaterialSet materials) {
        this.api = Objects.requireNonNull(api);
        this.materials = Objects.requireNonNull(materials);
        this.chunks = new ChunkManager(this, Objects.requireNonNull(origin));
    }

    /** 每帧在更新渲染原点后调用。世界切换或重新启用时，只触发一次全量失效。 */
    public void render(ClientLevel level, double x, double y, double z) {
        if (closed) return;
        Minecraft client = Minecraft.getInstance();
        if (level == null || client.level != level || !areTerrainMaterialsReady()) {
            clear();
            return;
        }
        if (world != level) {
            clear();
            textureSnapshot = snapshotTextures(client);
            world = level;
            epoch++;
            active = this;
            // allChanged 会在下一帧丢弃旧的可见性及编译状态，先保留原版已经构建的区段坐标。
            ViewArea area = client.levelRenderer.viewArea();
            if (area != null) {
                for (RenderSection section : area.getSections()) {
                    if (section.getSectionMesh().hasRenderableLayers()) {
                        recapture.enqueue(section.getSectionNode());
                    }
                }
            }
            client.levelExtractor.allChanged();
        } else {
            replayBuiltSections(client.levelRenderer.viewArea());
        }
        timer.beginFrame();
        try {
            chunks.updateVisibleChunks(x, y, z, timer, generate, draw);
        } finally {
            timer.endFrame();
        }
    }

    /** 原版只调度当前视锥内的脏区段。按帧限额补建之前可见的区段，使背后的阴影和反射恢复。 */
    private void replayBuiltSections(ViewArea area) {
        if (area == null || recapture.isEmpty()) return;
        RenderRegionCache cache = null;
        for (int i = 0; i < RECAPTURE_PER_FRAME && !recapture.isEmpty(); i++) {
            long node = recapture.dequeueLong();
            RenderSection section = area.getSections().getValue(node);
            if (section == null || section.getSectionNode() != node
                    || section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED) continue;
            int x = SectionPos.x(node), z = SectionPos.z(node);
            if (!hasNeighbours(x, z) || isSectionEmpty(x, SectionPos.y(node), z)) continue;
            if (cache == null) cache = new RenderRegionCache();
            section.compileAsync(cache.createRegion(world, node));
        }
    }

    private boolean hasNeighbours(int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!isChunkLoaded(x + dx, z + dz)) return false;
            }
        }
        return true;
    }

    public int loadedChunks() {
        return chunks.getLoadedChunkCount();
    }

    public int retainedPages() {
        return chunks.getTerrainDiagnostics().retainedPages();
    }

    /** 先禁止新快照进入，再让 ChunkManager 关闭旧队列并释放全部持有的网格。 */
    public void clear() {
        if (world == null) return;
        detach();
        chunks.clear();
    }

    private void detach() {
        if (active == this) active = null;
        world = null;
        textureSnapshot = null;
        recapture.clear();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        detach();
        chunks.destroy();
    }

    /** 在提取线程创建快照时记录代次，确保切换世界或重载区块之前排队的任务也会失效。 */
    public static BlockDataQueue.CaptureToken snapshot(ClientLevel level, int x, int z) {
        TerrainCapture26 session = active;
        return session != null && level == session.world ? BlockDataQueue.beginCapture(x, z) : null;
    }

    static TerrainTexturePolicy textures() {
        TerrainCapture26 session = active;
        return session == null ? null : session.textureSnapshot;
    }

    /** 图集重载会清空旧的索引和材质表。编译线程只持有当前代次的精灵信息，不读取正在更新的材质。 */
    private TerrainTexturePolicy snapshotTextures(Minecraft client) {
        if (!(materials instanceof TerrainTexturePolicy policy)) return null;
        var atlas = (AtlasAccessor) (Object) client.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        var entries = new HashMap<Object, TerrainTexturePolicy.SpriteFacts>();
        for (var sprite : atlas.rtxremix$sprites()) {
            var id = sprite.contents().name();
            var facts = policy.sprite(id);
            if (facts != null) entries.put(id, facts);
        }
        int mask = 0;
        for (int layer = 0; layer < TerrainRenderLayer.COUNT; layer++) {
            if (policy.hasSssMaterial(layer)) mask |= 1 << layer;
        }
        return new TextureSnapshot(Map.copyOf(entries), mask);
    }

    private record TextureSnapshot(Map<Object, TerrainTexturePolicy.SpriteFacts> sprites, int sssMask)
            implements TerrainTexturePolicy {
        @Override public SpriteFacts sprite(Object key) { return sprites.get(key); }
        @Override public boolean hasSssMaterial(int layer) { return (sssMask & (1 << layer)) != 0; }
    }

    public static void chunkRemoved(LevelChunk chunk) {
        TerrainCapture26 session = active;
        if (session != null && chunk.getLevel() == session.world) {
            session.chunks.onChunkUnloaded(chunk.getPos().x(), chunk.getPos().z());
        }
    }

    public static void sectionEmptied(long node) {
        if (active != null) {
            SectionLeftRenderSetQueue.enqueueEmptyCandidate(
                    SectionPos.x(node), SectionPos.y(node), SectionPos.z(node));
        }
    }

    @Override public RemixAPI remixApi() { return api; }
    @Override public TerrainMaterialSet terrainMaterials() { return materials; }
    @Override public boolean hasWorld() { return world != null; }
    @Override public long worldEpoch() { return epoch; }
    @Override public int viewDistanceChunks() { return Minecraft.getInstance().options.getEffectiveRenderDistance(); }
    @Override public int bottomSectionCoord() { return world.getMinSectionY(); }
    // 新版本的最高区段坐标含上界，核心按半开区间遍历。
    @Override public int topSectionCoord() { return world.getMaxSectionY() + 1; }
    @Override public float torchReferencePower() { return LightPower.torchReference(); }

    @Override
    public boolean areTerrainMaterialsReady() {
        return materials instanceof BlockTextureManager textures
                ? textures.isInitialized() : materials.atlasMaterial(TerrainRenderLayer.SOLID) != null;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return world != null && world.getChunkSource().getChunk(x, z, false) != null;
    }

    @Override
    public boolean isSectionEmpty(int x, int y, int z) {
        if (world == null || y < bottomSectionCoord() || y >= topSectionCoord()) return false;
        LevelChunk chunk = world.getChunkSource().getChunk(x, z, false);
        return chunk != null && chunk.getSection(chunk.getSectionIndexFromSectionY(y)).hasOnlyAir();
    }

    @Override
    public void scheduleResidentSectionRebuild(int x, int y, int z) {
        if (!isChunkLoaded(x, z)) return;
        Minecraft.getInstance().levelExtractor.setSectionDirty(x, y, z);
        recapture.enqueue(SectionPos.asLong(x, y, z));
    }

    @Override
    public TerrainLightReconciler.Radiance resolveRadiance(LightEntry entry) {
        float intensity = entry.hasIntensity() ? entry.intensity()
                : entry.lightLevel() * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL;
        intensity *= entry.authoredIntensityMultiplier();
        return new TerrainLightReconciler.Radiance(entry.colorR() * intensity,
                entry.colorG() * intensity, entry.colorB() * intensity);
    }
}
