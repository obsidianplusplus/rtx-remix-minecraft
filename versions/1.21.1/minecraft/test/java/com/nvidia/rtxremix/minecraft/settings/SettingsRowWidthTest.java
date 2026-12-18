/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * 原版设置控件的宽度固定。按最大值估算每个选项的整行宽度，
 * 避免标签显示不全或来回滚动。
 */
class SettingsRowWidthTest {

    /** 原版列表每行并排放置两个选项。 */
    private static final int OPTION_WIDGET_WIDTH = 150;
    /** 滑块和按钮的单侧文字边距。 */
    private static final int WIDGET_TEXT_MARGIN = 2;
    private static final int OPTION_TEXT_WIDTH = OPTION_WIDGET_WIDTH - 2 * WIDGET_TEXT_MARGIN;
    /** 方块光源列表的名称列宽。 */
    private static final int BLOCK_LIGHT_NAME_WIDTH = 150;
    /** 设置主页和分类页底部并排按钮的宽度。 */
    private static final int FOOTER_BUTTON_WIDTH = 98;

    /** 设置界面各按钮的实际宽度。 */
    private static final Map<String, Integer> BUTTON_WIDTHS = Map.of(
            "rtxremix.settings.reset", FOOTER_BUTTON_WIDTH,
            "rtxremix.settings.done", FOOTER_BUTTON_WIDTH,
            "rtxremix.settings.resetAll", FOOTER_BUTTON_WIDTH,
            "rtxremix.settings.configure", OPTION_WIDGET_WIDTH,
            "rtxremix.settings.openRemixMenu", OPTION_WIDGET_WIDTH);

    /**
     * {@code RtxSettingsCategoryScreen.fullWidthRows} 中的单列选项占用整行。
     */
    private static final int FULL_WIDTH_OPTION_WIDTH = 310;
    private static final int FULL_WIDTH_OPTION_TEXT_WIDTH = FULL_WIDTH_OPTION_WIDTH - 2 * WIDGET_TEXT_MARGIN;
    private static final Set<String> FULL_WIDTH_ROWS = Set.of("rtxremix.setting.framerate.unfocused");

    private static final String LABEL_PREFIX = "rtxremix.setting.";
    private static final String TOOLTIP_SUFFIX = ".tip";
    private static final String BLOCK_LIGHT_NAME_PREFIX = "rtxremix.setting.blockLights.";

    /**
     * 按 {@link RtxSettingsFactory} 定义的范围给出格式化后最宽的选项值。
     * 未登记的新选项会使测试失败。
     */
    private static final Map<String, String> WIDEST_VALUE = Map.ofEntries(
            entry("rtxremix.setting.dist.autoFade", "关闭"),
            entry("rtxremix.setting.dist.light", "自动"),
            entry("rtxremix.setting.dist.entity", "自动"),
            entry("rtxremix.setting.light.reach", "256"),
            entry("rtxremix.setting.framerate.unfocused", "250 帧/秒"),
            entry("rtxremix.setting.sky.enabled", "关闭"),
            entry("rtxremix.setting.sky.ambient", "关闭"),
            entry("rtxremix.setting.sky.haloFocus", "0.99"),
            entry("rtxremix.setting.sky.minimumCelestialWeatherVisibility", "1.00"),
            entry("rtxremix.setting.clouds.procedural", "程序生成"),
            entry("rtxremix.setting.clouds.vanillaEdgeSmoothness", "1.99"),
            entry("rtxremix.setting.clouds.size", "2.00"),
            entry("rtxremix.setting.clouds.height", "-128.00"),
            entry("rtxremix.setting.sky.sunIntensity", "100.00"),
            entry("rtxremix.setting.sky.moonIntensity", "10.00"),
            entry("rtxremix.setting.sky.dayAmbient", "5.00"),
            entry("rtxremix.setting.sky.nightAmbient", "10.00"),
            entry("rtxremix.setting.heldLights.underwaterFlames", "关闭"),
            entry("rtxremix.setting.materials.terrainEmission", "50.00×"),
            entry("rtxremix.setting.materials.smoothReliefMaps", "关闭"),
            entry("rtxremix.setting.post.exposure", "2.00"),
            entry("rtxremix.setting.post.shadows", "-5.00"),
            entry("rtxremix.setting.post.highlights", "10.00"),
            entry("rtxremix.setting.post.lowLightAdaptation", "-5.00"),
            entry("rtxremix.setting.post.highLightAdaptation", "10.00"));

    private final DefaultFont font = DefaultFont.load();
    private final Map<String, String> lang = loadLang();

    @Test
    void chineseLabelsAndPlaceholdersAreAvailableInTheFallbackLocale() {
        // Minecraft 对缺失的语言包回退到 en_us，不修改玩家选择的游戏语言。
        JsonObject chinese = readJson("/assets/rtx-remix-renderer/lang/zh_cn.json");
        assertEquals(chinese, readJson("/assets/rtx-remix-renderer/lang/en_us.json"));
        for (var entry : chinese.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue().getAsString();
            if (!key.equals("category.rtxremix") && !key.equals("rtxremix.settings.value.multiplier")) {
                assertTrue(value.codePoints().anyMatch(Character::isIdeographic), key);
            }
            boolean parameterized = switch (key) {
                case "rtxremix.settings.reset.confirm.title", "rtxremix.settings.reset.confirm.message",
                        "rtxremix.settings.tooltip.default", "rtxremix.settings.value.multiplier",
                        "rtxremix.settings.value.framerate" -> true;
                default -> false;
            };
            assertEquals(parameterized ? 1 : 0, value.split("%s", -1).length - 1, key);
        }
    }

    @Test
    void everyOptionRowFitsItsWidgetAtItsWidestValue() {
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, String> label : settingLabels().entrySet()) {
            if (label.getKey().startsWith(BLOCK_LIGHT_NAME_PREFIX)) {
                continue;
            }
            String widestValue = WIDEST_VALUE.get(label.getKey());
            assertNotNull(widestValue, "register the widest value of " + label.getKey()
                    + " in " + getClass().getSimpleName());
            String row = label.getValue() + ": " + widestValue;
            int width = font.width(row);
            int textWidth = FULL_WIDTH_ROWS.contains(label.getKey())
                    ? FULL_WIDTH_OPTION_TEXT_WIDTH : OPTION_TEXT_WIDTH;
            if (width > textWidth) {
                failures.add(String.format("%s is %d px, %d over: \"%s\"",
                        label.getKey(), width, width - textWidth, row));
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    @Test
    void everyBlockLightNameFitsItsColumn() {
        for (Map.Entry<String, String> label : settingLabels().entrySet()) {
            if (!label.getKey().startsWith(BLOCK_LIGHT_NAME_PREFIX)) {
                continue;
            }
            int width = font.width(label.getValue());
            assertTrue(width <= BLOCK_LIGHT_NAME_WIDTH, String.format(
                    "%s is %d px wide: \"%s\"", label.getKey(), width, label.getValue()));
        }
    }

    @Test
    void everyButtonLabelFitsItsWidget() {
        for (Map.Entry<String, Integer> button : BUTTON_WIDTHS.entrySet()) {
            String label = lang.get(button.getKey());
            assertNotNull(label, button.getKey() + " has no label");
            int width = font.width(label);
            int textWidth = button.getValue() - 2 * WIDGET_TEXT_MARGIN;
            assertTrue(width <= textWidth, String.format("%s is %d px, %d over: \"%s\"",
                    button.getKey(), width, width - textWidth, label));
        }
    }

    @Test
    void everyRegisteredWidestValueBelongsToALabel() {
        for (String key : WIDEST_VALUE.keySet()) {
            assertTrue(lang.containsKey(key), key + " is registered here but has no label");
        }
    }

    private Map<String, String> settingLabels() {
        Map<String, String> labels = new HashMap<>();
        for (Map.Entry<String, String> line : lang.entrySet()) {
            String key = line.getKey();
            if (key.startsWith(LABEL_PREFIX) && !key.endsWith(TOOLTIP_SUFFIX)) {
                labels.put(key, line.getValue());
            }
        }
        assertFalse(labels.isEmpty(), "no " + LABEL_PREFIX + "* labels in en_us.json");
        return labels;
    }

    private static Map<String, String> loadLang() {
        JsonObject json = readJson("/assets/rtx-remix-renderer/lang/en_us.json");
        Map<String, String> lang = new HashMap<>();
        for (Map.Entry<String, JsonElement> line : json.entrySet()) {
            lang.put(line.getKey(), line.getValue().getAsString());
        }
        return lang;
    }

    private static JsonObject readJson(String resource) {
        try (InputStream in = open(resource)) {
            return JsonParser.parseReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static InputStream open(String resource) {
        InputStream in = SettingsRowWidthTest.class.getResourceAsStream(resource);
        assertNotNull(in, resource + " is not on the test classpath");
        return in;
    }

    /**
     * 按原版字体的声明顺序读取位图字形。采用最右不透明列的宽度，
     * 按提供器高度缩放后加一个像素间距。汉字由外部字体提供，按全宽计。
     */
    private static final class DefaultFont {

        private final Map<Integer, Integer> advances = new HashMap<>();

        static DefaultFont load() {
            DefaultFont font = new DefaultFont();
            font.loadSpaceProvider(readJson("/assets/minecraft/font/include/space.json"));
            for (JsonElement provider
                    : readJson("/assets/minecraft/font/include/default.json").getAsJsonArray("providers")) {
                font.loadBitmapProvider(provider.getAsJsonObject());
            }
            return font;
        }

        int width(String text) {
            int width = 0;
            for (int codePoint : text.codePoints().toArray()) {
                if (Character.isIdeographic(codePoint)) {
                    // Unifont 全宽字形按 8 像素加 1 像素间距估算。
                    width += 9;
                    continue;
                }
                Integer advance = advances.get(codePoint);
                assertNotNull(advance, String.format(
                        "U+%04X in \"%s\" is not in the default font's bitmap providers",
                        codePoint, text));
                width += advance;
            }
            return width;
        }

        private void loadSpaceProvider(JsonObject spaceFont) {
            JsonObject provider = spaceFont.getAsJsonArray("providers").get(0).getAsJsonObject();
            for (Map.Entry<String, JsonElement> advance
                    : provider.getAsJsonObject("advances").entrySet()) {
                advances.putIfAbsent(advance.getKey().codePointAt(0), advance.getValue().getAsInt());
            }
        }

        private void loadBitmapProvider(JsonObject provider) {
            String file = provider.get("file").getAsString();
            String texture = "/assets/minecraft/textures/" + file.substring(file.indexOf(':') + 1);
            BufferedImage image = readImage(texture);
            JsonArray rows = provider.getAsJsonArray("chars");
            int columns = rows.get(0).getAsString().codePointCount(0, rows.get(0).getAsString().length());
            int cellWidth = image.getWidth() / columns;
            int cellHeight = image.getHeight() / rows.size();
            float scale = (provider.has("height") ? provider.get("height").getAsInt() : 8)
                    / (float) cellHeight;
            for (int row = 0; row < rows.size(); row++) {
                int[] codePoints = rows.get(row).getAsString().codePoints().toArray();
                for (int column = 0; column < codePoints.length; column++) {
                    if (codePoints[column] == 0) {
                        continue;
                    }
                    int glyphWidth = glyphWidth(image, cellWidth, cellHeight, column, row);
                    advances.putIfAbsent(codePoints[column], (int) (0.5 + glyphWidth * scale) + 1);
                }
            }
        }

        private static int glyphWidth(BufferedImage image, int cellWidth, int cellHeight,
                int column, int row) {
            for (int x = cellWidth - 1; x >= 0; x--) {
                for (int y = 0; y < cellHeight; y++) {
                    int alpha = image.getRGB(column * cellWidth + x, row * cellHeight + y) >>> 24;
                    if (alpha != 0) {
                        return x + 1;
                    }
                }
            }
            return 0;
        }

        private static BufferedImage readImage(String resource) {
            try (InputStream in = open(resource)) {
                return ImageIO.read(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
