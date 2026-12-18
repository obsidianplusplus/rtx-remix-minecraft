/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.entity.EntityOwner26;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin({EntityRenderState.class, BlockEntityRenderState.class})
abstract class EntityStateMixin implements EntityOwner26 {
    @Unique private Object rtxremix$owner;

    @Override
    public void rtxremix$setOwner(Object owner) {
        rtxremix$owner = owner;
    }

    @Override
    public Object rtxremix$owner() {
        return rtxremix$owner;
    }
}
