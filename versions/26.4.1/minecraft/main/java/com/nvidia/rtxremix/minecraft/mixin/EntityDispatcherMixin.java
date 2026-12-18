/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import com.nvidia.rtxremix.minecraft.entity.EntityOwner26;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityDispatcherMixin {
    @Inject(method = "extractEntity", at = @At("RETURN"))
    private void rtxremix$owner(Entity entity, float delta, CallbackInfoReturnable<EntityRenderState> result) {
        ((EntityOwner26) result.getReturnValue()).rtxremix$setOwner(entity);
    }

    @Inject(method = "submit", at = @At("HEAD"))
    private void rtxremix$begin(EntityRenderState state, CameraRenderState camera, double x, double y, double z,
                                PoseStack poses, SubmitNodeCollector collector, CallbackInfo ci) {
        EntityCapture26.enterOwner(state);
    }

    @Inject(method = "submit", at = @At("RETURN"))
    private void rtxremix$end(CallbackInfo ci) {
        EntityCapture26.leaveOwner();
    }
}
