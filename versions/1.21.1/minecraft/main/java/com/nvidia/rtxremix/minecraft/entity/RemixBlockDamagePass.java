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

/** 在原版绘制方块裂纹时捕获几何并交给实体提交器处理。 */
public final class RemixBlockDamagePass {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixBlockDamagePass.class);

    private static final String TYPE_KEY = "minecraft:block_breaking";

    /** 破坏裂纹与地形面共面，采用地形贴花的方式处理深度。 */
    static final RemixEntitySubmitter.PartCategoryPolicy TERRAIN_DECAL =
            role -> InstanceCategoryBit.DECAL_STATIC;

    /** 由原版执行模型绘制，外部提供矩阵栈和顶点接收器，便于替换捕获目标。 */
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

    /** 用单位矩阵调用原版破坏模型渲染器，使顶点留在方块局部空间。 */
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
            // 模型绘制可能原地移动根矩阵，异常退出时也要恢复矩阵与捕获上下文。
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

    /** 每帧清理本帧未捕获的方块位置对应的所有者标记。 */
    public void finishFrame() {
        owners.endFrame();
        failures.endFrame();
    }

    /** 每个正在破坏的方块位置对应唯一的身份标记，在连续绘制期间保持不变。 */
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

    /** 仿照原版叠加顶点接收器，将裂纹纹理投影到方块各面。 */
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

        /** 将下次绘制的顶点转发给指定接收器。 */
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
            Direction face = Direction.getNearest(x, y, z);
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
