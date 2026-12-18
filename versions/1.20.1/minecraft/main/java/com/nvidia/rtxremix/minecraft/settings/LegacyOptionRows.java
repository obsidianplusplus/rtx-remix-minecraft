/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;

/** 旧版原生 OptionsList 仅接收选项，使用相同的滚动列表容纳标题、按钮和滑块。 */
final class LegacyOptionRows extends ContainerObjectSelectionList<LegacyOptionRows.Row> {
    private final List<Runnable> pending = new ArrayList<>();

    LegacyOptionRows(Minecraft client, int width, int height) {
        super(client, width, height, 33, height - 33, 24);
    }

    @Override public int getRowWidth() { return 310; }
    @Override protected int getScrollbarPosition() { return getRowLeft() + 314; }

    void addSmall(AbstractWidget left, AbstractWidget right) {
        addEntry(new Row(right == null ? List.of(left) : List.of(left, right)));
    }

    void addSmall(OptionInstance<?>[] options) {
        for (int i = 0; i < options.length; i += 2) {
            addSmall(button(options[i], 150), i + 1 < options.length ? button(options[i + 1], 150) : null);
        }
    }

    void addBig(OptionInstance<?> option) {
        addSmall(button(option, 310), null);
    }

    private AbstractWidget button(OptionInstance<?> option, int width) {
        return option.createButton(Minecraft.getInstance().options, 0, 0, width);
    }

    OptionInstance<?> option(RtxSetting<?> setting) {
        return RtxOptionFactory.toOption(setting, pending);
    }

    void applyUnsavedChanges() {
        pending.forEach(Runnable::run);
    }

    static final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> widgets;

        Row(List<AbstractWidget> widgets) { this.widgets = widgets; }

        @Override public List<? extends GuiEventListener> children() { return widgets; }
        @Override public List<? extends NarratableEntry> narratables() { return widgets; }

        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            for (int i = 0; i < widgets.size(); i++) {
                AbstractWidget widget = widgets.get(i);
                widget.setX(x + i * 160);
                widget.setY(y);
                widget.render(graphics, mouseX, mouseY, partialTick);
            }
        }
    }
}
