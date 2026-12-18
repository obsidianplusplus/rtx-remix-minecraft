/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.InstanceCategoryBit;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** 在原版绘制破坏裂纹的位置捕获几何体，通过实体提交器绘制方块表面的裂纹贴花。 */
public final class RemixBlockDamagePass {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixBlockDamagePass.class);

    private static final String TYPE_KEY = "minecraft:block_breaking";

    /** 裂纹与地形面共面，使用与地形叠层相同的处理。 */
    static final RemixEntitySubmitter.PartCategoryPolicy TERRAIN_DECAL =
            role -> InstanceCategoryBit.DECAL_STATIC;

    /** 保留原版破坏动画渲染逻辑，允许调用者替换矩阵栈和顶点消费者。 */
    @FunctionalInterface
    public interface BlockDamageRenderCall {
        void render(PoseStack matrices, VertexConsumer consumer);
    }

    private final RecyclingMatrixStack matrices = new RecyclingMatrixStack();
    private final RemixVertexConsumerProvider provider = new RemixVertexConsumerProvider();
    private final CrackProjector projector = new CrackProjector();
    private final PositionOwners owners = new PositionOwners();
    private final FailureLogThrottle failures =
            new FailureLogThrottle(FailureLogReporter.forLogger(LOGGER), "Block damage");
    private float[] reusableBoneData = new float[0];

    /** 在单位矩阵下捕获单个方块的破坏模型，提交方块局部坐标中的裂纹。 */
    public void capture(BlockPos pos, int stage, BlockDamageRenderCall call,
                        RemixEntitySubmitter submitter) {
        EntityRenderContext ctx = EntityRenderContext.get();
        provider.beginEntity();
        matrices.pushPose();
        ctx.begin(true);
        List<RemixVertexConsumerProvider.CapturedLayer> layers;
        try {
            VertexConsumer crack = provider.getBuffer(
                    ModelBakery.DESTROY_TYPES.get(stage));
            call.render(matrices, projector.target(crack));
            layers = provider.endEntity();
        } catch (Exception e) {
            failures.noteFailure("capturing", "block damage", pos, e);
            return;
        } finally {
            // 即使原版渲染抛出异常，也必须恢复矩阵栈和捕获状态。
            matrices.reset();
            ctx.reset();
        }
        if (layers.isEmpty()) {
            return;
        }

        reusableBoneData = ctx.snapshotBoneTransforms(reusableBoneData);
        RemixEntityPass.EntityCaptureResult result = new RemixEntityPass.EntityCaptureResult(
                owners.ownerFor(pos.asLong()),
                Vec3.atLowerCornerOf(pos),
                0.0f,
                layers,
                reusableBoneData,
                ctx.getBoneCount(),
                TYPE_KEY,
                false);
        try {
            submitter.submitEntity(result, TERRAIN_DECAL);
        } catch (Exception e) {
            failures.noteFailure("submitting", "block damage", pos, e);
        }
    }

    /** 每帧提交完成后释放未被捕获的方块位置标记。 */
    public void finishFrame() {
        owners.endFrame();
        failures.endFrame();
    }

    /** 每个正在破坏的方块位置保留一个唯一标记，供跨帧识别。 */
    static final class PositionOwners {
        private static final class Owner {
            long lastSeenFrame;
        }

        private final Long2ObjectOpenHashMap<Owner> owners = new Long2ObjectOpenHashMap<>();
        private long frame;

        Object ownerFor(long packedPos) {
            Owner owner = owners.get(packedPos);
            if (owner == null) {
                owner = new Owner();
                owners.put(packedPos, owner);
            }
            owner.lastSeenFrame = frame;
            return owner;
        }

        void endFrame() {
            if (!owners.isEmpty()) {
                owners.values().removeIf(owner -> owner.lastSeenFrame != frame);
            }
            frame++;
        }

        int size() {
            return owners.size();
        }
    }

    /** 仿照原版叠层顶点消费者，将裂纹材质投影到方块表面。 */
    static final class CrackProjector implements VertexConsumer {
        private final Quaternionf[] faceRotations = new Quaternionf[Direction.values().length];
        private final Vector3f projected = new Vector3f();
        private VertexConsumer target;
        private float x, y, z;

        CrackProjector() {
            for (Direction face : Direction.values()) {
                faceRotations[face.ordinal()] = face.getRotation();
            }
        }

        /** 将下一次绘制的顶点转发给指定目标。 */
        CrackProjector target(VertexConsumer target) {
            this.target = target;
            return this;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
            target.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            target.setColor(0xFFFFFFFF);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            target.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            target.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            Direction face = Direction.getApproximateNearest(x, y, z);
            projected.set(this.x, this.y, this.z)
                    .rotateY(Mth.PI)
                    .rotateX(-Mth.HALF_PI)
                    .rotate(faceRotations[face.ordinal()]);
            target.setUv(-projected.x, -projected.y);
            target.setNormal(x, y, z);
            return this;
        }
    }
}
