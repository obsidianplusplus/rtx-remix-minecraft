/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.OptionsSubScreen;
import net.minecraft.network.chat.Component;

/** 使用双列表格编辑内置方块光源的亮度倍率。 */
final class RtxBlockLightsScreen extends OptionsSubScreen {

    private final RtxSettings settings;
    private final Runnable saveSettings;
    private final List<BlockLightMultiplierSlider> sliders = new ArrayList<>();

    RtxBlockLightsScreen(Screen parent, RtxSettings settings, Runnable saveSettings) {
        super(
                parent,
                Minecraft.getInstance().options,
                Component.translatable("rtxremix.settings.blockLights.title"));
        this.settings = settings;
        this.saveSettings = saveSettings;
    }


    private LegacyOptionRows list;

    @Override
    protected void init() {
        if (list != null) list.applyUnsavedChanges();
        list = addRenderableWidget(new LegacyOptionRows(minecraft, width, height));
        addOptions();
        addFooter();
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        boolean handled = super.mouseReleased(x, y, button);
        list.applyUnsavedChanges();
        return handled;
    }

    @Override
    public boolean keyReleased(int key, int code, int modifiers) {
        boolean handled = super.keyReleased(key, code, modifiers);
        list.applyUnsavedChanges();
        return handled;
    }

    @Override
    public void render(GuiGraphics graphics, int x, int y, float delta) {
        super.render(graphics, x, y, delta);
        graphics.drawCenteredString(font, title, width / 2, 12, 0xffffffff);
    }

    @SuppressWarnings("unchecked")
    private void addOptions() {
        sliders.clear();
        this.list.addSmall(
                new StringWidget(
                        150,
                        20,
                        Component.translatable("rtxremix.settings.blockLights.block")
                                .withStyle(ChatFormatting.BOLD),
                        this.font),
                new StringWidget(
                        150,
                        20,
                        Component.translatable("rtxremix.settings.blockLights.intensity")
                                .withStyle(ChatFormatting.BOLD),
                        this.font));

        for (RtxSetting<?> raw : settings.group(SettingGroup.BLOCK_LIGHTS)) {
            RtxSetting<Double> setting = (RtxSetting<Double>) raw;
            StringWidget name =
                    new StringWidget(150, 20, Component.translatable(setting.labelKey()), this.font);
            name.setTooltip(Tooltip.create(Component.translatable(setting.tooltipKey())));
            BlockLightMultiplierSlider slider = new BlockLightMultiplierSlider(setting);
            sliders.add(slider);
            this.list.addSmall(name, slider);
        }
    }

    private void addFooter() {
        addRenderableWidget(Button.builder(
                Component.translatable("rtxremix.settings.reset"), button -> confirmReset())
                .tooltip(Tooltip.create(Component.translatable("rtxremix.settings.reset.tip")))
                .bounds(width / 2 - 102, height - 27, 98, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("rtxremix.settings.done"),
                button -> onClose()).bounds(width / 2 + 4, height - 27, 98, 20).build());
    }

    private boolean commitPendingValues() {
        boolean changed = false;
        for (BlockLightMultiplierSlider slider : sliders) {
            changed |= slider.commit();
        }
        return changed;
    }

    private void confirmReset() {
        boolean pendingChanged = commitPendingValues();
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            boolean rebuild = pendingChanged;
            if (confirmed) {
                rebuild |= settings.hasOverrides(SettingGroup.BLOCK_LIGHTS);
                settings.resetGroup(SettingGroup.BLOCK_LIGHTS);
            }
            if (saveSettings != null) {
                saveSettings.run();
            }
            if (rebuild) {
                MinecraftRuntime.rebuildLoadedTerrain();
            }
            this.minecraft.setScreen(new RtxBlockLightsScreen(this.lastScreen, settings, saveSettings));
        }, Component.translatable(
                        "rtxremix.settings.reset.confirm.title",
                        Component.translatable("rtxremix.settings.blockLights.title")),
                Component.translatable(
                        "rtxremix.settings.reset.confirm.message",
                        Component.translatable("rtxremix.settings.blockLights.title")),
                Component.translatable("rtxremix.settings.confirm"),
                Component.translatable("rtxremix.settings.cancel")));
    }

    @Override
    public void onClose() {
        boolean changed = commitPendingValues();
        if (saveSettings != null) {
            saveSettings.run();
        }
        if (changed) {
            MinecraftRuntime.rebuildLoadedTerrain();
        }
        this.minecraft.setScreen(this.lastScreen);
    }
}
