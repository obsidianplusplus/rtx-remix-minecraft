/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import com.nvidia.rtxremix.minecraft.mixin.EntityRenderDispatcherAccessor;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.ClientViewDistance;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

/** 捕获实体并交给提交器。画面内实体沿用原版遍历，画面外按距离和光源归属补采。 */
public class RemixEntityPass {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixEntityPass.class);

    /** 每帧考虑的最大实体候选数量，避免场景拥挤时阻塞渲染线程。 */
    private static final int MAX_ENTITIES = EntitySweepPlanner.DEFAULT_MAX_ENTITIES;
    private static final int DEFAULT_ENTITY_CULL_CHUNKS = 7;
    private static final int DEFAULT_ENTITY_CULL_BLOCKS = DEFAULT_ENTITY_CULL_CHUNKS * 16;

    /** 比该距离更近的画面外实体始终重新计算姿态。 */
    private static final double POSE_REUSE_MIN_BLOCKS = 64.0;
    private static final double POSE_REUSE_MIN_SQ = POSE_REUSE_MIN_BLOCKS * POSE_REUSE_MIN_BLOCKS;

    private static final int POSE_REFRESH_FRAMES = 4;

    private static final int TYPE_LOG_INTERVAL = 300;

    private final RemixVertexConsumerProvider provider = new RemixVertexConsumerProvider();
    /** 按类型统计会引入逐实体的哈希查询和排序，仅在启用分析时执行。 */
    private static final boolean TYPE_SUMMARY_ENABLED =
            Boolean.getBoolean("rtxremix.debug.entityTypeSummary");
    private final Map<String, int[]> typeCounts = new HashMap<>();
    private final RecyclingMatrixStack sharedMatrices = new RecyclingMatrixStack();
    private final IdentityHashMap<EntityType<?>, String> entityTypeKeyCache = new IdentityHashMap<>();
    private final EntitySweepPlanner<Entity> sweepPlanner =
            new EntitySweepPlanner<>(MAX_ENTITIES);
    private final IntOpenHashSet capturedIds = new IntOpenHashSet(MAX_ENTITIES);
    private boolean frameActive = false;
    private int frameEntityCount, frameLayerCount, frameBoneCount, frameCapSkipped;
    // 分别统计 Java 捕获和原生提交成本。
    private long frameCaptureNanos, frameSubmitNanos, frameOffSweepNanos;
    private int frameOffCount, frameOffDraws, frameOffReused;
    private Vec3 firstPersonShadowModelOffset = Vec3.ZERO;
    // 在本轮提交前后读取累计计数差值，排除其他提交来源。
    private int frameDraws, frameMeshCreates;

    /** 保存已捕获的长方体部件，回放时无需访问模型。 */
    private static final class SnapshotPart {
        ModelPart.Polygon[] sides;
        TextureAtlasSprite sprite;
        int tint;
        int bone;
    }

    private static final class SnapshotLayer {
        RenderType renderLayer;
        int layerIndex;
        SnapshotPart[] parts = new SnapshotPart[0];
        int partCount;

        /** 扩容时保留已经创建的部件对象。 */
        void resize(int count) {
            if (parts.length < count) {
                parts = Arrays.copyOf(parts, count);
            }
            for (int i = 0; i < count; i++) {
                if (parts[i] == null) {
                    parts[i] = new SnapshotPart();
                }
            }
            partCount = count;
        }
    }

    /** 保留动画姿态，便于远处画面外实体复用。 */
    private static final class PoseSnapshot {
        SnapshotLayer[] layers = new SnapshotLayer[0];
        int layerCount;
        float[] boneData = new float[0];
        int boneCount;
        String typeKey;
        long frame;

        void resizeLayers(int count) {
            if (layers.length < count) {
                layers = Arrays.copyOf(layers, count);
            }
            for (int i = 0; i < count; i++) {
                if (layers[i] == null) {
                    layers[i] = new SnapshotLayer();
                }
            }
            layerCount = count;
        }
    }

    private final Int2ObjectOpenHashMap<PoseSnapshot> poseSnapshots = new Int2ObjectOpenHashMap<>();
    private final RemixVertexConsumerProvider replayProvider = new RemixVertexConsumerProvider();
    private ClientLevel snapshotWorld;
    private long sweepFrame;
    private float[] reusableBoneData = new float[0];
    private int typeLogFrames = 0;
    private long capSkippedSinceSummary = 0;
    private boolean capWarnActive = false;
    private long submitFailuresSinceSummary = 0;
    private boolean submitErrorActive = false;
    private volatile int entityCullBlocks = DEFAULT_ENTITY_CULL_BLOCKS;
    /** 查询该实体在当前帧是否拥有 Remix 光源。 */
    private final IntPredicate lightOwners;

    public RemixEntityPass(IntPredicate lightOwners) {
        this.lightOwners = lightOwners;
    }

    /** 回收长期未提交的实体姿态。 */
    private void evictStalePoseSnapshots() {
        if (poseSnapshots.size() <= MAX_ENTITIES) {
            return;
        }
        long oldest = sweepFrame - (long) POSE_REFRESH_FRAMES * 4L;
        poseSnapshots.values().removeIf(snapshot -> snapshot.frame < oldest);
    }

    /** 清除全部姿态，避免模型或精灵图更新后沿用旧引用。 */
    public void discardPoseSnapshots() {
        poseSnapshots.clear();
    }

    /** 丢弃上一帧未执行提交时遗留的捕获窗口。 */
    public void resetFrame() {
        frameActive = false;
    }

    /** 原版开始世界绘制时开启本帧捕获。 */
    public void beginFrame(RemixEntitySubmitter submitter) {
        if (frameActive) {
            return;
        }
        frameActive = true;
        capturedIds.clear();
        frameEntityCount = 0;
        frameLayerCount = 0;
        frameBoneCount = 0;
        frameCapSkipped = 0;
        frameCaptureNanos = 0L;
        frameSubmitNanos = 0L;
        frameOffSweepNanos = 0L;
        frameOffCount = 0;
        frameOffDraws = 0;
        frameOffReused = 0;
        frameDraws = 0;
        frameMeshCreates = 0;
        submitter.beginFrame();
    }

    /** 经原版分发器捕获单个实体后立即提交。 */
    public boolean captureAndSubmit(Entity entity, EntityRenderDispatcher dispatcher,
                                    float tickDelta, RemixEntitySubmitter submitter) {
        return captureAndSubmit(entity, dispatcher, tickDelta, submitter, false);
    }

    private boolean captureAndSubmit(Entity entity, EntityRenderDispatcher dispatcher,
                                     float tickDelta, RemixEntitySubmitter submitter,
                                     boolean snapshotPose) {
        if (!capturedIds.add(entity.getId())) {
            return false;
        }
        long captureStart = System.nanoTime();
        // 场景光源已产生真实阴影，跳过原版脚底的平面阴影。
        boolean hadShadows =
                ((EntityRenderDispatcherAccessor) dispatcher)
                        .rtxremix$getRenderShadows();
        dispatcher.setRenderShadow(false);
        EntityCaptureResult result;
        try {
            result = renderOneEntity(entity, dispatcher, tickDelta,
                    isFirstPersonLocalPlayer(Minecraft.getInstance(), entity));
        } catch (Exception e) {
            LOGGER.error("Error capturing entity {}: {}", entity.getType(), e.getMessage());
            return true;
        } finally {
            dispatcher.setRenderShadow(hadShadows);
        }
        long captured = System.nanoTime();
        frameCaptureNanos += captured - captureStart;
        if (result == null) {
            return true;
        }
        if (!submitToScene(entity, result, submitter)) {
            return true;
        }
        if (snapshotPose) {
            snapshotPose(entity, result);
        }
        frameEntityCount++;
        frameLayerCount += result.layers().size();
        frameBoneCount += result.boneCount();
        if (TYPE_SUMMARY_ENABLED) {
            int[] typeStats = typeCounts.computeIfAbsent(result.entityTypeKey(), k -> new int[3]);
            typeStats[0]++;
            typeStats[1] += result.layers().size();
            typeStats[2] += result.boneCount();
        }
        return true;
    }

    /** 将每次提交的错误限制在当前实体内，后续实体仍可继续绘制。 */
    private boolean submitToScene(Entity entity, EntityCaptureResult result,
                                  RemixEntitySubmitter submitter) {
        long submitStart = System.nanoTime();
        int drawsBefore = submitter.getLastDrawCount();
        int meshCreatesBefore = submitter.getLastMeshCreateCount();
        try {
            Vec3 renderOffset = result.firstPersonLocalPlayer()
                    ? firstPersonShadowModelOffset
                    : Vec3.ZERO;
            submitter.submitEntity(result, renderOffset.x, renderOffset.y, renderOffset.z);
            return true;
        } catch (Exception e) {
            noteSubmitFailure(entity, e);
            return false;
        } finally {
            frameSubmitNanos += System.nanoTime() - submitStart;
            frameDraws += submitter.getLastDrawCount() - drawsBefore;
            frameMeshCreates += submitter.getLastMeshCreateCount() - meshCreatesBefore;
        }
    }

    /** 同一轮错误只记录首次失败，避免重复刷屏。 */
    private void noteSubmitFailure(Entity entity, Exception e) {
        submitFailuresSinceSummary++;
        if (submitErrorActive) {
            return;
        }
        submitErrorActive = true;
        LOGGER.error("Error submitting entity {}: {} (further submit failures are counted, "
                + "not logged, until a {}-frame window passes without one)",
                entity.getType(), e.getMessage(), TYPE_LOG_INTERVAL);
    }

    /** 本帧实体统计包含原地捕获和视锥外补采。 */
    public record FrameStats(int entityCount, int layerCount, int boneCount,
                             int drawCount, int meshCreates, int capSkipped,
                             int captureMicros, int submitMicros,
                             int offFrustumCount, int offSweepMicros,
                             int offFrustumDraws, int offFrustumReused,
                             int poolSize) {}

    /** 结束本帧捕获，补采原版视锥跳过的附近实体并回收旧实例。 */
    public FrameStats finishFrame(ClientLevel world, Vec3 cameraPos, float tickDelta,
                                  Vec3 firstPersonShadowModelOffset,
                                  RemixEntitySubmitter submitter) {
        this.firstPersonShadowModelOffset = firstPersonShadowModelOffset;
        beginFrame(submitter);
        Minecraft client = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = client == null ? null : client.getEntityRenderDispatcher();
        // 实体编号只在当前世界唯一，切换世界后旧快照可能指向不同实体。
        if (world != snapshotWorld) {
            snapshotWorld = world;
            poseSnapshots.clear();
        }
        sweepFrame++;
        if (dispatcher != null) {
            try (ProfileScope offScreenScope = ProfileScope.begin("Entities offscreen")) {
                captureOffFrustum(world, cameraPos, tickDelta, dispatcher, submitter);
            }
        }
        evictStalePoseSnapshots();

        if (++typeLogFrames >= TYPE_LOG_INTERVAL) {
            // 一次正常的捕获结束后允许再次报告容量不足或提交异常。
            if (capSkippedSinceSummary == 0) {
                capWarnActive = false;
            }
            if (submitFailuresSinceSummary == 0) {
                submitErrorActive = false;
            }
            if (TYPE_SUMMARY_ENABLED) {
                logEntityTypeSummary();
                typeCounts.clear();
            }
            capSkippedSinceSummary = 0;
            submitFailuresSinceSummary = 0;
            typeLogFrames = 0;
        }

        frameActive = false;
        return new FrameStats(frameEntityCount, frameLayerCount, frameBoneCount,
                frameDraws, frameMeshCreates,
                frameCapSkipped,
                (int) (frameCaptureNanos / 1000L), (int) (frameSubmitNanos / 1000L),
                frameOffCount, (int) (frameOffSweepNanos / 1000L), frameOffDraws,
                frameOffReused,
                submitter.getPoolSize());
    }

    /** 补采范围内被原版视锥剔除的实体，使其仍可参与阴影和反射。 */
    private void captureOffFrustum(ClientLevel world, Vec3 cameraPos, float tickDelta,
                                   EntityRenderDispatcher dispatcher, RemixEntitySubmitter submitter) {
        if (!sweepPlanner.begin(capturedIds.size())) {
            return;
        }
        // 从此处开始计时以覆盖世界遍历和候选堆构造。
        long sweepStart = System.nanoTime();
        long captureNanosBefore = frameCaptureNanos;
        long submitNanosBefore = frameSubmitNanos;
        double maxDistSq = getEffectiveEntityRenderDistance();
        maxDistSq *= maxDistSq;
        for (Entity entity : world.entitiesForRendering()) {
            if (capturedIds.contains(entity.getId())) {
                continue;
            }
            double distSq = entity.distanceToSqr(cameraPos);
            boolean ownsLight = lightOwners.test(entity.getId());
            sweepPlanner.offer(entity, distSq, maxDistSq, ownsLight);
        }
        int drawsBefore = frameDraws;
        try {
            int skipped = sweepPlanner.overflowCount();
            if (skipped > 0) {
                frameCapSkipped = skipped;
                capSkippedSinceSummary += skipped;
                if (!capWarnActive) {
                    capWarnActive = true;
                    LOGGER.warn("Entity capture cap ({}) reached: {} in-range entities not captured "
                            + "this frame (capturing closest first; see Ent.Skipped counter)",
                            MAX_ENTITIES, skipped);
                }
            }
            for (int i = 0, n = sweepPlanner.size(); i < n; i++) {
                Entity entity = sweepPlanner.get(i);
                if (submitOffFrustum(entity, cameraPos, tickDelta, dispatcher, submitter)) {
                    frameOffCount++;
                }
            }
            frameOffDraws = frameDraws - drawsBefore;
            // 捕获和提交各自独立计时，补采扫描不重复累计这两项。
            frameOffSweepNanos = (System.nanoTime() - sweepStart)
                    - (frameCaptureNanos - captureNanosBefore)
                    - (frameSubmitNanos - submitNanosBefore);
        } finally {
            // 立即断开引用，避免帧间切换世界时保留旧世界。
            sweepPlanner.clear();
        }
    }

    private void logEntityTypeSummary() {
        if (typeCounts.isEmpty() && capSkippedSinceSummary == 0 && submitFailuresSinceSummary == 0) return;
        int frames = typeLogFrames > 0 ? typeLogFrames : 1;
        StringBuilder sb = new StringBuilder("\n=== Entity Type Breakdown (")
                .append(frames).append(" frames) ===\n");
        sb.append(String.format("  %-35s %8s %8s %8s\n", "Type", "Ent/frm", "Lay/frm", "Bone/frm"));
        typeCounts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]))
                .forEach(e -> {
                    int[] s = e.getValue();
                    sb.append(String.format("  %-35s %8.1f %8.1f %8.1f\n",
                            e.getKey(),
                            s[0] / (double) frames,
                            s[1] / (double) frames,
                            s[2] / (double) frames));
                });
        if (capSkippedSinceSummary > 0) {
            sb.append(String.format("  capture cap (%d) skipped: %.1f entities/frame\n",
                    MAX_ENTITIES, capSkippedSinceSummary / (double) frames));
        }
        if (submitFailuresSinceSummary > 0) {
            sb.append(String.format("  submit failures: %.1f entities/frame\n",
                    submitFailuresSinceSummary / (double) frames));
        }
        sb.append("==========================================");
        LOGGER.info(sb.toString());
    }

    /** 最大捕获距离以区块为单位，零表示跟随游戏视距。 */
    public void setEntityCullDistance(int chunks) {
        entityCullBlocks = Math.max(0, chunks) * 16;
    }

    /** 返回以区块为单位的捕获距离。 */
    public int getEntityCullDistance() {
        return entityCullBlocks / 16;
    }

    /** 提交单个视锥外实体，距离足够远且快照可用时复用已记录的姿态。 */
    private boolean submitOffFrustum(Entity entity, Vec3 cameraPos, float tickDelta,
                                     EntityRenderDispatcher dispatcher,
                                     RemixEntitySubmitter submitter) {
        boolean far = entity.distanceToSqr(cameraPos) > POSE_REUSE_MIN_SQ;
        if (far) {
            PoseSnapshot snapshot = poseSnapshots.get(entity.getId());
            // 错开刷新时机以分摊开销，按快照年龄限制延迟上限。
            boolean dueRefresh = snapshot == null
                    || sweepFrame - snapshot.frame >= POSE_REFRESH_FRAMES
                    || Math.floorMod(entity.getId() + sweepFrame, POSE_REFRESH_FRAMES) == 0;
            if (!dueRefresh && capturedIds.add(entity.getId())) {
                if (replayPose(entity, snapshot, tickDelta, submitter)) {
                    frameOffReused++;
                    return true;
                }
                // 回放失败时改为完整捕获，不能重复登记实体编号。
                capturedIds.remove(entity.getId());
            }
        }
        return captureAndSubmit(entity, dispatcher, tickDelta, submitter, far);
    }

    /** 记录可回放的姿态，使后续帧无需再次计算实体模型。 */
    private void snapshotPose(Entity entity, EntityCaptureResult result) {
        List<RemixVertexConsumerProvider.CapturedLayer> layers = result.layers();
        // 先判断能否回放，再修改现有快照。
        for (RemixVertexConsumerProvider.CapturedLayer layer : layers) {
            RemixCapturingConsumer consumer = layer.consumer();
            for (int p = 0, n = consumer.getPartCount(); p < n; p++) {
                if (consumer.getPartSides(p) == null) {
                    // 实体拾取物品等变化会使旧姿态失效，需及时移除。
                    poseSnapshots.remove(entity.getId());
                    return;
                }
            }
        }

        PoseSnapshot snapshot = poseSnapshots.get(entity.getId());
        if (snapshot == null) {
            snapshot = new PoseSnapshot();
            poseSnapshots.put(entity.getId(), snapshot);
        }
        snapshot.resizeLayers(layers.size());
        for (int i = 0; i < layers.size(); i++) {
            RemixVertexConsumerProvider.CapturedLayer layer = layers.get(i);
            RemixCapturingConsumer consumer = layer.consumer();
            SnapshotLayer snapLayer = snapshot.layers[i];
            snapLayer.renderLayer = layer.renderLayer();
            snapLayer.layerIndex = layer.layerIndex();
            int partCount = consumer.getPartCount();
            snapLayer.resize(partCount);
            for (int p = 0; p < partCount; p++) {
                SnapshotPart part = snapLayer.parts[p];
                part.sides = consumer.getPartSides(p);
                part.sprite = consumer.getPartSprite(p);
                part.tint = consumer.getPartTint(p);
                part.bone = consumer.getPartBone(p);
            }
        }
        // 骨骼数组在实体间共用，持久化时必须复制。
        int boneFloats = result.boneCount() * 12;
        if (snapshot.boneData.length < boneFloats) {
            snapshot.boneData = new float[boneFloats];
        }
        System.arraycopy(result.boneData(), 0, snapshot.boneData, 0, boneFloats);
        snapshot.boneCount = result.boneCount();
        snapshot.typeKey = result.entityTypeKey();
        snapshot.frame = sweepFrame;
    }

    /** 回放已记录的姿态，同时重新计算当前世界变换。 */
    private boolean replayPose(Entity entity, PoseSnapshot snapshot, float tickDelta,
                               RemixEntitySubmitter submitter) {
        replayProvider.beginEntity();
        for (int i = 0; i < snapshot.layerCount; i++) {
            SnapshotLayer layer = snapshot.layers[i];
            VertexConsumer buffer = replayProvider.getBuffer(layer.renderLayer);
            if (!(buffer instanceof RemixCapturingConsumer consumer)) {
                replayProvider.endEntity();
                return false;
            }
            // 保留图层首次分配的序号，使外壳偏移与原始网格一致。
            consumer.setLayerIndex(layer.layerIndex);
            for (int p = 0; p < layer.partCount; p++) {
                SnapshotPart part = layer.parts[p];
                consumer.replayCuboidPart(part.sides, part.tint, part.bone, part.sprite);
            }
        }

        List<RemixVertexConsumerProvider.CapturedLayer> layers = replayProvider.endEntity();
        if (layers.isEmpty()) {
            return false;
        }
        EntityCaptureResult result = new EntityCaptureResult(
                entity,
                entity.getPosition(tickDelta),
                Mth.lerp(tickDelta, entity.yRotO, entity.getYRot()),
                layers,
                snapshot.boneData,
                snapshot.boneCount,
                snapshot.typeKey,
                false);
        if (!submitToScene(entity, result, submitter)) {
            // 场景拒绝已成功回放的姿态时，重新捕获也会提交相同结果。
            return true;
        }

        // 回放成功的实体同样计入本帧提交数量。
        frameEntityCount++;
        frameLayerCount += layers.size();
        frameBoneCount += snapshot.boneCount;
        if (TYPE_SUMMARY_ENABLED) {
            int[] typeStats = typeCounts.computeIfAbsent(snapshot.typeKey, k -> new int[3]);
            typeStats[0]++;
            typeStats[1] += layers.size();
            typeStats[2] += snapshot.boneCount;
        }
        return true;
    }

    private double getEffectiveEntityRenderDistance() {
        double minecraftDistance = ClientViewDistance.blocks();
        int cap = entityCullBlocks;
        return cap > 0 ? Math.min(minecraftDistance, cap) : minecraftDistance;
    }

    /** 通过原版流水线渲染并捕获单个实体。 */
    private EntityCaptureResult renderOneEntity(Entity entity,
                                                 EntityRenderDispatcher dispatcher,
                                                 float tickDelta,
                                                 boolean firstPersonLocalPlayer) {
        Vec3 entityPos = entity.getPosition(tickDelta);
        float yaw = Mth.lerp(tickDelta, entity.yRotO, entity.getYRot());

        // 捕获不使用原版光照值。
        int light = LightTexture.FULL_BRIGHT;

        provider.beginEntity();
        EntityRenderContext ctx = EntityRenderContext.get();

        sharedMatrices.pushPose();
        try {
            dispatcher.render(entity, 0.0, 0.0, 0.0, tickDelta, sharedMatrices, provider, light);
        } finally {
            // 渲染中途抛出异常时也要重置捕获上下文和矩阵。
            sharedMatrices.reset();
            ctx.reset();
        }

        List<RemixVertexConsumerProvider.CapturedLayer> layers = provider.endEntity();

        if (layers.isEmpty()) {
            return null;
        }

        // 骨骼数据会在绘制下一实体前消费完毕，只需一个可复用缓冲区。
        reusableBoneData = ctx.snapshotBoneTransforms(reusableBoneData);
        float[] boneData = reusableBoneData;
        int boneCount = ctx.getBoneCount();

        String typeKey = entityTypeKeyCache.computeIfAbsent(entity.getType(),
                t -> BuiltInRegistries.ENTITY_TYPE.getKey(t).toString());

        return new EntityCaptureResult(
            entity,
            entityPos,
            yaw,
            layers,
            boneData,
            boneCount,
            typeKey,
            firstPersonLocalPlayer
        );
    }

    private static boolean isFirstPersonLocalPlayer(Minecraft client, Entity entity) {
        return entity == client.player && client.options.getCameraType().isFirstPerson();
    }

    // 捕获结果。

    /** 保存一个模型所有者通过原版流水线绘制后的完整捕获数据。 */
    public record EntityCaptureResult(
        Object owner,
        Vec3 worldPos,
        float yaw,
        List<RemixVertexConsumerProvider.CapturedLayer> layers,
        float[] boneData,
        int boneCount,
        String entityTypeKey,
        boolean firstPersonLocalPlayer
    ) implements CapturedEntity {
        @Override
        public double worldX() {
            return worldPos.x;
        }

        @Override
        public double worldY() {
            return worldPos.y;
        }

        @Override
        public double worldZ() {
            return worldPos.z;
        }
    }
}
