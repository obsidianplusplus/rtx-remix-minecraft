/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.input.RemixInputGate;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;

/** RTX Remix 设置分类主页。 */
public final class RtxSettingsScreen extends Screen {

    private final Screen parent;
    private final RtxSettings settings;
    private final Runnable saveSettings;

    public RtxSettingsScreen(Screen parent, RtxSettings settings, Runnable saveSettings) {
        super(Component.translatable("rtxremix.settings.title"));
        this.parent = parent;
        this.settings = settings;
        this.saveSettings = saveSettings;
    }

    @Override
    protected void init() {
        LegacyOptionRows categories = addRenderableWidget(new LegacyOptionRows(minecraft, width, height));
        for (SettingCategory category : SettingCategory.values()) {
            if (!settings.category(category).isEmpty()) {
                categories.addSmall(Button.builder(Component.translatable(category.labelKey()),
                        button -> minecraft.setScreen(new RtxSettingsCategoryScreen(
                                this, settings, saveSettings, category))).width(310).build(), null);
            }
        }
        var remix = openRemixMenuButton();
        remix.setWidth(310);
        categories.addSmall(remix, null);
        addRenderableWidget(Button.builder(Component.translatable("rtxremix.settings.resetAll"),
                button -> confirmReset()).tooltip(Tooltip.create(
                        Component.translatable("rtxremix.settings.resetAll.tip")))
                .bounds(width / 2 - 102, height - 27, 98, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("rtxremix.settings.done"),
                button -> onClose()).bounds(width / 2 + 4, height - 27, 98, 20).build());
    }

    @Override
    public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, delta);
        graphics.drawCenteredString(font, title, width / 2, 12, 0xffffffff);
    }

    private Button openRemixMenuButton() {
        return Button.builder(
                        Component.translatable("rtxremix.settings.openRemixMenu"),
                        // 等当前点击分发完成，再让菜单接管输入并释放按键。
                        button -> this.minecraft.tell(() -> MinecraftRuntime.openRemixMenu(
                                RemixInputGate.Menu.GRAPHICS_SETTINGS)))
                .tooltip(Tooltip.create(Component.translatable("rtxremix.settings.openRemixMenu.tip")))
                .width(204)
                .build();
    }



    /**
     * 重置后必须创建新界面。原版布局只初始化一次，在同一界面上重复调用 init()
     * 会叠加标题、列表和页脚，分类页和方块光源页还会叠加半透明背景。
     */
    private void confirmReset() {
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                boolean rebuildBlockLights =
                        settings.hasOverrides(SettingGroup.BLOCK_LIGHTS);
                settings.resetAll();
                BlockTextureManager textures = BlockTextureManager.get();
                boolean rebuildMaterials = textures != null
                        && textures.commitTerrainEmissionMultiplier();
                if (saveSettings != null) {
                    saveSettings.run();
                }
                if (rebuildMaterials) {
                    MinecraftRuntime.rebuildTerrainForMaterialSettings();
                } else if (rebuildBlockLights) {
                    MinecraftRuntime.rebuildLoadedTerrain();
                }
            }
            this.minecraft.setScreen(new RtxSettingsScreen(parent, settings, saveSettings));
        }, Component.translatable("rtxremix.settings.resetAll.confirm.title"),
                Component.translatable("rtxremix.settings.resetAll.confirm.message"),
                Component.translatable("rtxremix.settings.confirm"),
                Component.translatable("rtxremix.settings.cancel")));
    }

    @Override
    public void onClose() {
        if (saveSettings != null) {
            saveSettings.run();
        }
        this.minecraft.setScreen(this.parent);
    }
}
