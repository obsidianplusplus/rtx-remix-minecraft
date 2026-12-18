/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.minecraft.light.HeldLightState;
import com.nvidia.rtxremix.minecraft.particle.ParticleTint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.mixin.ParticleManagerAccessor;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** 仅在渲染线程中用物品当前的变换绘制火焰和烟雾，第一人称和第三人称使用相同的粒子图集。 */
public final class HeldItemEffectsRenderer {

    private static final RenderType EFFECT_LAYER =
            RenderType.entityTranslucentEmissive(TextureAtlas.LOCATION_PARTICLES);
    private static final float TICKS_PER_SECOND = 20.0f;
    private static final int OPAQUE = 255;
    private static final int WHITE = 255;
    private static final int SMOKE_ALPHA = Math.round(HeldItemSmoke.OPACITY * 255.0f);
    private static final int SMOKE_GREY = Math.round(ParticleTint.SOOT_GREY * 255.0f);

    private static final Matrix4f scratchPose = new Matrix4f();
    private static final Vector3f scratchAnchor = new Vector3f();
    private static final Vector3f scratchScale = new Vector3f();
    private static final HeldItemSmoke.Puff[] scratchPuffs = new HeldItemSmoke.Puff[HeldItemSmoke.SLOTS];

    static {
        for (int i = 0; i < scratchPuffs.length; i++) scratchPuffs[i] = new HeldItemSmoke.Puff();
    }

    private HeldItemEffectsRenderer() {}

    /** 手持火焰熄灭时，物品纹理本身的自发光也必须关闭。 */
    public static boolean isDoused(ItemStack stack) {
        if (HeldItemFlame.particleFor(stack) == null) return false;
        LivingEntity holder = (LivingEntity) EntityRenderContext.get().getHeldItemHolder();
        return holder != null && !HeldLightState.isLit(holder, stack);
    }

    /** 在手持模式下绘制燃烧中的火焰和烟雾，进入与离开时保持物品模型矩阵不变。 */
    public static void render(ItemStack stack, ItemDisplayContext mode,
                              PoseStack matrices, MultiBufferSource consumers,
                              BakedModel model) {
        EntityRenderContext context = EntityRenderContext.get();
        if (!context.isRemixPass() || !HeldItemFlame.isHandMode(mode)) return;
        SimpleParticleType flameParticle = HeldItemFlame.particleFor(stack);
        if (flameParticle == null) return;
        // 展示实体也可采用手持姿态，但没有持有者，不受玩家熄灭状态影响。
        LivingEntity holder = (LivingEntity) context.getHeldItemHolder();
        if (holder != null && !HeldLightState.isLit(holder, stack)) return;

        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;
        SpriteSet flameSprites = spriteProvider(client, flameParticle);
        SpriteSet smokeSprites = spriteProvider(client, ParticleTypes.SMOKE);
        if (flameSprites == null || smokeSprites == null) return;

        Quaternionfc facing = client.gameRenderer.getMainCamera().rotation();
        Quaternionfc frame = HeldItemFlame.riseFrame(mode, facing);
        double ticks = client.level.getGameTime() + client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        float phase = mode.ordinal();
        float cameraOffset = HeldItemFlame.cameraOffset(mode);
        // 无法确定眼睛位置时，保持默认深度。
        Vector3fc eye = context.getEye();
        float depthFraction = HeldItemFlame.depthFraction(mode);
        Matrix4f itemPose = matrices.last().pose();
        // 手持模型会缩小，火焰与烟雾也需匹配同一比例。
        float displayScale = model.getTransforms().getTransform(mode).scale.x;
        VertexConsumer buffer = consumers.getBuffer(EFFECT_LAYER);

        matrices.pushPose();
        PoseStack.Pose entry = matrices.last();
        entry.normal().rotation(facing);

        double seconds = ticks / TICKS_PER_SECOND;
        HeldItemFlame.composePose(itemPose, displayScale, facing, frame,
                HeldItemFlame.flicker(seconds, phase), HeldItemFlame.bob(seconds, phase),
                cameraOffset, eye, depthFraction, scratchAnchor, scratchScale, scratchPose);
        entry.pose().set(scratchPose);
        // 刚生成的粒子使用提供器中的首张精灵图。
        emitQuad(buffer, entry, flameSprites.get(0, 1), WHITE, OPAQUE);

        // 休眠槽位也要提交，以保持部件序号及保留实例的身份稳定。
        if (HeldItemSmoke.showsFor(mode, MinecraftRuntime.isFirstPersonSmokeEnabled())) {
            HeldItemSmoke.evaluate(ticks, phase, scratchPuffs);
            for (HeldItemSmoke.Puff puff : scratchPuffs) {
                HeldItemSmoke.composePose(itemPose, displayScale, facing, frame, puff, cameraOffset, eye,
                        depthFraction, scratchAnchor, scratchScale, scratchPose);
                entry.pose().set(scratchPose);
                emitQuad(buffer, entry, smokeSprites.get(puff.age, puff.maxAge),
                        SMOKE_GREY, SMOKE_ALPHA);
            }
        }
        matrices.popPose();
    }

    private static SpriteSet spriteProvider(Minecraft client, ParticleType<?> particle) {
        Object provider = ((ParticleManagerAccessor) client.particleEngine)
                .getSpriteAwareFactories()
                .get(BuiltInRegistries.PARTICLE_TYPE.getKey(particle));
        return provider instanceof SpriteSet spriteProvider ? spriteProvider : null;
    }

    /** 在局部 XY 平面绘制单位四边形，正面朝 +Z，精灵顶部朝 +Y，顶点色与纹理相乘。 */
    private static void emitQuad(VertexConsumer buffer, PoseStack.Pose entry, TextureAtlasSprite sprite,
                                 int grey, int alpha) {
        float u0 = sprite.getU0();
        float u1 = sprite.getU1();
        float v0 = sprite.getV0();
        float v1 = sprite.getV1();
        vertex(buffer, entry, -1.0f, -1.0f, u0, v1, grey, alpha);
        vertex(buffer, entry, 1.0f, -1.0f, u1, v1, grey, alpha);
        vertex(buffer, entry, 1.0f, 1.0f, u1, v0, grey, alpha);
        vertex(buffer, entry, -1.0f, 1.0f, u0, v0, grey, alpha);
    }

    private static void vertex(VertexConsumer buffer, PoseStack.Pose entry,
                               float x, float y, float u, float v, int grey, int alpha) {
        buffer.addVertex(entry, x, y, 0.0f)
                .setColor(grey, grey, grey, alpha)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(LightTexture.FULL_BRIGHT)
                .setNormal(entry, 0.0f, 0.0f, 1.0f);
    }
}
