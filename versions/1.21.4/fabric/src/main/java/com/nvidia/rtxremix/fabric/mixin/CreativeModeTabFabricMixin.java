/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CreativeModeTab.class)
abstract class CreativeModeTabFabricMixin {
    @Inject(method = "buildContents", at = @At("TAIL"))
    private void rtxremix$addBeacon(CallbackInfo ci) {
        CreativeModeTab tab = (CreativeModeTab) (Object) this;
        if (BuiltInRegistries.CREATIVE_MODE_TAB.getValue(CreativeModeTabs.FUNCTIONAL_BLOCKS) == tab) {
            ItemStack stack = new ItemStack(CopperBeaconBlock.INSTANCE);
            tab.getDisplayItems().add(stack);
            tab.getSearchTabDisplayItems().add(stack);
        }
    }
}
