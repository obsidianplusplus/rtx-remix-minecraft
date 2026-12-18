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

/** 在原版遍历实体时捕获模型并提交给 Remix。补充视锥外仍可能投射阴影或出现在反射中的实体，以缓存姿态降低额外开销。 */
public class RemixEntityPass {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixEntityPass.class);

    /** 限制每帧处理的候选实体数量，避免在实体密集场景中停顿。 */
    private static final int MAX_ENTITIES = EntitySweepPlanner.DEFAULT_MAX_ENTITIES;
    private static final int DEFAULT_ENTITY_CULL_CHUNKS = 7;
    private static final int DEFAULT_ENTITY_CULL_BLOCKS = DEFAULT_ENTITY_CULL_CHUNKS * 16;

    /** 视锥外但距离小于此值的实体始终重新计算姿态，确保近处的阴影与反射不滞后。 */
    private static final double POSE_REUSE_MIN_BLOCKS = 64.0;
    private static final double POSE_REUSE_MIN_SQ = POSE_REUSE_MIN_BLOCKS * POSE_REUSE_MIN_BLOCKS;

    private static final int POSE_REFRESH_FRAMES = 4;

    private static final int TYPE_LOG_INTERVAL = 300;

    private final RemixVertexConsumerProvider provider = new RemixVertexConsumerProvider();
    /** 按实体类型细分耗时需要逐实体查表并排序，仅在需要诊断时启用。 */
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
    // 分开记录 Java 捕获和本地提交耗时，便于判断瓶颈。
    private long frameCaptureNanos, frameSubmitNanos, frameOffSweepNanos;
    private int frameOffCount, frameOffDraws, frameOffReused;
    private Vec3 firstPersonShadowModelOffset = Vec3.ZERO;
    // 取本轮提交前后累计计数的差值，排除其他绘制阶段。
    private int frameDraws, frameMeshCreates;

    /** 保存捕获的单个长方体部件，以便不再调用原模型也能重放姿态。 */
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

        /** 为指定数量的部件预留空间，扩容时复用已有对象。 */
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

    /** 缓存动画姿态，供远处视锥外的实体重放，省去再次计算模型的开销。 */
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
    /** 查询该实体本帧是否拥有 Remix 光源，补采阶段必须同时提交光源外壳。 */
    private final IntPredicate lightOwners;

    public RemixEntityPass(IntPredicate lightOwners) {
        this.lightOwners = lightOwners;
    }

    /** 清除较长时间未提交的实体姿态。 */
    private void evictStalePoseSnapshots() {
        if (poseSnapshots.size() <= MAX_ENTITIES) {
            return;
        }
        long oldest = sweepFrame - (long) POSE_REFRESH_FRAMES * 4L;
        poseSnapshots.values().removeIf(snapshot -> snapshot.frame < oldest);
    }

    /** 模型或精灵重载后旧引用不再有效，丢弃所有姿态。 */
    public void discardPoseSnapshots() {
        poseSnapshots.clear();
    }

    /** 放弃上一帧未能正常提交的捕获周期。 */
    public void resetFrame() {
        frameActive = false;
    }

    /** 在原版世界绘制开始时启动本帧的实体捕获周期。 */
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

    /** 通过原版分派器捕获并立即提交单个实体，允许下一个实体复用缓冲区。 */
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
        // Remix 直接从场景光源追踪阴影，无需提交原版的椭圆阴影面。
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

    /** 将单个实体交给提交器。捕获或提交故障仅影响当前实体。 */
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

    /** 每次连续失败只记录第一次，避免场景中同一故障刷屏。 */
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

    /** 统计本帧原位捕获和视锥外补采的实体及部件。 */
    public record FrameStats(int entityCount, int layerCount, int boneCount,
                             int drawCount, int meshCreates, int capSkipped,
                             int captureMicros, int submitMicros,
                             int offFrustumCount, int offSweepMicros,
                             int offFrustumDraws, int offFrustumReused,
                             int poolSize) {}

    /** 在本帧结束时补采原版视锥裁剪跳过的实体，再发布统计。 */
    public FrameStats finishFrame(ClientLevel world, Vec3 cameraPos, float tickDelta,
                                  Vec3 firstPersonShadowModelOffset,
                                  RemixEntitySubmitter submitter) {
        this.firstPersonShadowModelOffset = firstPersonShadowModelOffset;
        beginFrame(submitter);
        Minecraft client = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = client == null ? null : client.getEntityRenderDispatcher();
        // 实体编号仅在同一世界内有效，切换后必须清空旧姿态，防止编号复用。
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
            // 正常完成一帧后重新允许报告容量告警和提交错误。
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

    /** 按距离补采被原版视锥剔除的实体。发光实体即使距离较远也需要补齐模型。 */
    private void captureOffFrustum(ClientLevel world, Vec3 cameraPos, float tickDelta,
                                   EntityRenderDispatcher dispatcher, RemixEntitySubmitter submitter) {
        if (!sweepPlanner.begin(capturedIds.size())) {
            return;
        }
        // 从此处开始计时，把世界遍历和候选堆构建计入选择耗时。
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
            // 捕获与提交单列统计，从补采耗时中扣除，避免重复记账。
            frameOffSweepNanos = (System.nanoTime() - sweepStart)
                    - (frameCaptureNanos - captureNanosBefore)
                    - (frameSubmitNanos - submitNanosBefore);
        } finally {
            // 立即释放引用，避免两帧之间切换世界时意外保留旧世界。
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

    /** 设置实体捕获距离，单位为区块，零表示跟随游戏视距。 */
    public void setEntityCullDistance(int chunks) {
        entityCullBlocks = Math.max(0, chunks) * 16;
    }

    /** 返回以区块计的实体捕获距离。 */
    public int getEntityCullDistance() {
        return entityCullBlocks / 16;
    }

    /** 提交单个视锥外实体。距离较远且快照仍有效时复用姿态。 */
    private boolean submitOffFrustum(Entity entity, Vec3 cameraPos, float tickDelta,
                                     EntityRenderDispatcher dispatcher,
                                     RemixEntitySubmitter submitter) {
        boolean far = entity.distanceToSqr(cameraPos) > POSE_REUSE_MIN_SQ;
        if (far) {
            PoseSnapshot snapshot = poseSnapshots.get(entity.getId());
            // 分散刷新时机以平衡各帧工作量，同时限制快照最长使用时间。
            boolean dueRefresh = snapshot == null
                    || sweepFrame - snapshot.frame >= POSE_REFRESH_FRAMES
                    || Math.floorMod(entity.getId() + sweepFrame, POSE_REFRESH_FRAMES) == 0;
            if (!dueRefresh && capturedIds.add(entity.getId())) {
                if (replayPose(entity, snapshot, tickDelta, submitter)) {
                    frameOffReused++;
                    return true;
                }
                // 重放失败时撤销对该编号的占用，允许重新捕获模型。
                capturedIds.remove(entity.getId());
            }
        }
        return captureAndSubmit(entity, dispatcher, tickDelta, submitter, far);
    }

    /** 记录姿态，便于后续帧直接重新提交该实体。 */
    private void snapshotPose(Entity entity, EntityCaptureResult result) {
        List<RemixVertexConsumerProvider.CapturedLayer> layers = result.layers();
        // 更新缓存前先检查姿态能否完整重放，避免失败时只写入一半。
        for (RemixVertexConsumerProvider.CapturedLayer layer : layers) {
            RemixCapturingConsumer consumer = layer.consumer();
            for (int p = 0, n = consumer.getPartCount(); p < n; p++) {
                if (consumer.getPartSides(p) == null) {
                    // 捡起物品等行为可能使实体不再支持快照，此时必须移除旧记录。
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
        // 多个实体共用骨骼暂存数组，快照必须保留独立副本。
        int boneFloats = result.boneCount() * 12;
        if (snapshot.boneData.length < boneFloats) {
            snapshot.boneData = new float[boneFloats];
        }
        System.arraycopy(result.boneData(), 0, snapshot.boneData, 0, boneFloats);
        snapshot.boneCount = result.boneCount();
        snapshot.typeKey = result.entityTypeKey();
        snapshot.frame = sweepFrame;
    }

    /** 复用已记录的姿态并重新读取世界变换，确保模型跟随实体移动。 */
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
            // 保留图层首次分配的编号，因为网格中的外壳偏移取决于该编号。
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
            // 重放成功但场景拒绝提交时，完整重捕也会产生相同数据。
            return true;
        }

        // 按正常捕获的方式统计重放成功的实体，确保计数与场景一致。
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

    /** 通过原版绘制管线捕获单个实体，按实体局部坐标保留模型并单独传递世界变换。 */
    private EntityCaptureResult renderOneEntity(Entity entity,
                                                 EntityRenderDispatcher dispatcher,
                                                 float tickDelta,
                                                 boolean firstPersonLocalPlayer) {
        Vec3 entityPos = entity.getPosition(tickDelta);
        float yaw = Mth.lerp(tickDelta, entity.yRotO, entity.getYRot());

        // 捕获时忽略原版光照，传入的光照值不影响结果。
        int light = LightTexture.FULL_BRIGHT;

        provider.beginEntity();
        EntityRenderContext ctx = EntityRenderContext.get();

        sharedMatrices.pushPose();
        try {
            dispatcher.render(entity, 0.0, 0.0, 0.0, yaw, tickDelta, sharedMatrices, provider, light);
        } finally {
            // 渲染器异常时也要复位两处状态，因为异常会跳过分派器返回位置的钩子。
            sharedMatrices.reset();
            ctx.reset();
        }

        List<RemixVertexConsumerProvider.CapturedLayer> layers = provider.endEntity();

        if (layers.isEmpty()) {
            return null;
        }

        // 提交器在捕获下一实体之前即消费骨骼数据，因此可以复用同一个缓冲区。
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

    /** 单个模型所有者经原版管线绘制后产生的图层、骨骼和提交所需的状态。 */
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
