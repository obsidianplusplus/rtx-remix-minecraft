/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.OptionsSubScreen;
import net.minecraft.network.chat.Component;

/** 单个 RTX 设置分类的原版选项列表。 */
final class RtxSettingsCategoryScreen extends OptionsSubScreen {

    private final RtxSettings settings;
    private final Runnable saveSettings;
    private final SettingCategory category;

    RtxSettingsCategoryScreen(
            Screen parent,
            RtxSettings settings,
            Runnable saveSettings,
            SettingCategory category) {
        super(parent, Minecraft.getInstance().options, Component.translatable(category.labelKey()));
        this.settings = settings;
        this.saveSettings = saveSettings;
        this.category = category;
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
        for (SettingGroup group : SettingGroup.values()) {
            if (group.category() != category) {
                continue;
            }
            List<RtxSetting<?>> groupSettings = settings.group(group);
            if (groupSettings.isEmpty()) {
                continue;
            }
            if (opensSubscreen(group)) {
                this.list.addSmall(
                        new StringWidget(
                                150,
                                20,
                                Component.translatable(group.labelKey()).withStyle(ChatFormatting.BOLD),
                                this.font),
                        Button.builder(
                                        Component.translatable("rtxremix.settings.configure"),
                                        button -> this.minecraft.setScreen(
                                                new RtxBlockLightsScreen(
                                                        this, settings, saveSettings)))
                                .width(150)
                                .build());
                continue;
            }

            StringWidget header = new StringWidget(
                    310,
                    20,
                    Component.translatable(group.labelKey()).withStyle(ChatFormatting.BOLD),
                    this.font);
            this.list.addSmall(header, null);

            List<OptionInstance<?>> options = new ArrayList<>();
            for (RtxSetting<?> setting : groupSettings) {
                options.add(list.option(setting));
            }
            if (fullWidthRows(group)) {
                options.forEach(this.list::addBig);
            } else {
                this.list.addSmall(options.toArray(new OptionInstance<?>[0]));
            }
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

    private void confirmReset() {
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                resetCurrentScreen();
                if (saveSettings != null) {
                    saveSettings.run();
                }
                if (commitTerrainEmission()) {
                    MinecraftRuntime.rebuildTerrainForMaterialSettings();
                }
                this.minecraft.setScreen(
                        new RtxSettingsCategoryScreen(
                                this.lastScreen, settings, saveSettings, category));
            } else {
                this.minecraft.setScreen(this);
            }
        }, Component.translatable("rtxremix.settings.reset.confirm.title",
                        Component.translatable(category.labelKey())),
                Component.translatable("rtxremix.settings.reset.confirm.message",
                        Component.translatable(category.labelKey())),
                Component.translatable("rtxremix.settings.confirm"),
                Component.translatable("rtxremix.settings.cancel")));
    }

    private void resetCurrentScreen() {
        for (SettingGroup group : resettableGroups(category)) {
            settings.resetGroup(group);
        }
    }

    static List<SettingGroup> resettableGroups(SettingCategory category) {
        List<SettingGroup> groups = new ArrayList<>();
        for (SettingGroup group : SettingGroup.values()) {
            if (group.category() == category && !opensSubscreen(group)) {
                groups.add(group);
            }
        }
        return List.copyOf(groups);
    }

    private static boolean opensSubscreen(SettingGroup group) {
        return group == SettingGroup.BLOCK_LIGHTS;
    }

    private static boolean fullWidthRows(SettingGroup group) {
        return group == SettingGroup.FRAMERATE;
    }

    private boolean commitTerrainEmission() {
        BlockTextureManager textures = BlockTextureManager.get();
        return category == SettingCategory.MATERIALS
                && textures != null
                && textures.commitTerrainEmissionMultiplier();
    }

    @Override
    public void onClose() {
        if (this.list != null) {
            this.list.applyUnsavedChanges();
        }
        if (saveSettings != null) {
            saveSettings.run();
        }
        if (commitTerrainEmission()) {
            MinecraftRuntime.rebuildTerrainForMaterialSettings();
        }
        this.minecraft.setScreen(this.lastScreen);
    }
}
