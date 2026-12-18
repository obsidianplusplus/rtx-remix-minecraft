/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.fabric.RtxRemixMod;
import com.nvidia.rtxremix.minecraft.settings.MinecraftSettingsButton;
import java.util.ArrayList;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(OptionsScreen.class)
abstract class OptionsScreenFabricMixin extends Screen {
    @Unique private AbstractWidget rtxremix$button;

    protected OptionsScreenFabricMixin(Component title) {
        super(title);
    }

    @Inject(method = "repositionElements", at = @At("TAIL"))
    private void rtxremix$settings(CallbackInfo ci) {
        if (rtxremix$button != null) {
            removeWidget(rtxremix$button);
            rtxremix$button = null;
        }
        var runtime = RtxRemixMod.CLIENT_RUNTIME;
        if (runtime.settings() == null) {
            return;
        }
        var widgets = new ArrayList<AbstractWidget>();
        for (var child : children()) {
            if (child instanceof AbstractWidget widget) {
                widgets.add(widget);
            }
        }
        MinecraftSettingsButton.add(minecraft, this, width, height, widgets,
                runtime.settings(), runtime::saveSettings);
        rtxremix$button = addRenderableWidget(widgets.getLast());
    }
}
