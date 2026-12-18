/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.minecraft.mixin.EntityRenderDispatcherAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.phys.Vec3;

/** 在原版分派方块实体时捕获几何，交由实体提交器处理。 */
public final class RemixBlockEntityPass {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixBlockEntityPass.class);

    /** 放置的旗帜和盾牌属于静态世界几何，其图案按静态贴花处理。 */
    static final RemixEntitySubmitter.PartCategoryPolicy STATIC_WORLD_CANVASES =
            role -> role == RemixEntitySubmitter.PatternCanvasRole.PATTERN
                    ? InstanceCategoryBit.DECAL_STATIC
                    : 0;

    /** 沿用原版分派器绘制流程，外部提供矩阵栈和顶点缓冲区。 */
    @FunctionalInterface
    public interface BlockEntityRenderCall {
        void render(PoseStack matrices, MultiBufferSource provider);
    }

    /** 本帧方块实体的统计值。仅计算本阶段新增的部件与网格创建次数。 */
    public record FrameStats(int count, int parts, int meshCreates,
                             int captureMicros, int submitMicros) {}

    private final RecyclingMatrixStack matrices = new RecyclingMatrixStack();
    private final RemixVertexConsumerProvider provider = new RemixVertexConsumerProvider();
    private final IdentityHashMap<BlockEntityType<?>, String> typeKeyCache = new IdentityHashMap<>();
    private final FailureLogThrottle failures =
            new FailureLogThrottle(FailureLogReporter.forLogger(LOGGER), "Block entity");
    // 在捕获下一个方块实体前，提交器已使用完骨骼数据，因此可复用缓冲区。
    private float[] reusableBoneData = new float[0];

    private int frameCount, frameParts, frameMeshCreates;
    private long frameCaptureNanos, frameSubmitNanos;

    /** 在单位矩阵上调用原版方块实体渲染器并提交捕获结果。 */
    public void capture(BlockEntity be, BlockEntityRenderCall call,
                        EntityRenderDispatcher dispatcher, RemixEntitySubmitter submitter) {
        long captureStart = System.nanoTime();
        EntityRenderContext ctx = EntityRenderContext.get();
        boolean hadShadows = ((EntityRenderDispatcherAccessor) dispatcher).rtxremix$getRenderShadows();
        dispatcher.setRenderShadow(false);
        provider.beginEntity();
        provider.setBlockOrigin(be.getBlockPos());
        matrices.pushPose();
        ctx.begin(true);
        List<RemixVertexConsumerProvider.CapturedLayer> layers;
        try {
            call.render(matrices, provider);
            layers = provider.endEntity();
        } catch (Exception e) {
            failures.noteFailure("capturing", "block entity " + typeKey(be), be.getBlockPos(), e);
            return;
        } finally {
            // 即使中途抛出异常，也要恢复根矩阵及捕获状态，防止下一个实体继承旧状态。
            matrices.reset();
            dispatcher.setRenderShadow(hadShadows);
            ctx.reset();
        }
        frameCaptureNanos += System.nanoTime() - captureStart;
        if (layers.isEmpty()) {
            // 原版分派器可能因视距检查未绘制任何几何。骨骼数为零时无需复制快照。
            return;
        }

        reusableBoneData = ctx.snapshotBoneTransforms(reusableBoneData);
        RemixEntityPass.EntityCaptureResult result = new RemixEntityPass.EntityCaptureResult(
                be,
                Vec3.atLowerCornerOf(be.getBlockPos()),
                0.0f,
                layers,
                reusableBoneData,
                ctx.getBoneCount(),
                typeKey(be),
                false);
        submit(be, result, submitter);
    }

    /** 向提交器交付单个方块实体，由提交器管理该所有者的常驻部件与回收。 */
    private void submit(BlockEntity be, RemixEntityPass.EntityCaptureResult result,
                        RemixEntitySubmitter submitter) {
        long submitStart = System.nanoTime();
        int partsBefore = submitter.getLastDrawCount();
        int meshCreatesBefore = submitter.getLastMeshCreateCount();
        try {
            submitter.submitEntity(result, STATIC_WORLD_CANVASES);
            frameCount++;
        } catch (Exception e) {
            failures.noteFailure("submitting", "block entity " + typeKey(be), be.getBlockPos(), e);
        } finally {
            frameSubmitNanos += System.nanoTime() - submitStart;
            frameParts += submitter.getLastDrawCount() - partsBefore;
            frameMeshCreates += submitter.getLastMeshCreateCount() - meshCreatesBefore;
        }
    }

    /** 在帧末统一报告并清零方块实体的统计值。 */
    public FrameStats finishFrame() {
        failures.endFrame();
        FrameStats stats = new FrameStats(frameCount, frameParts, frameMeshCreates,
                (int) (frameCaptureNanos / 1000L), (int) (frameSubmitNanos / 1000L));
        frameCount = 0;
        frameParts = 0;
        frameMeshCreates = 0;
        frameCaptureNanos = 0L;
        frameSubmitNanos = 0L;
        return stats;
    }

    private String typeKey(BlockEntity be) {
        return typeKeyCache.computeIfAbsent(be.getType(),
                type -> BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type).toString());
    }
}
