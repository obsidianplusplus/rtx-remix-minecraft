/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.asJsonParseException;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.immutableSet;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.rejectUnknownFields;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.requireDouble;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.requireField;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.requireFloat;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.requireLong;
import static com.nvidia.rtxremix.minecraft.camera.CameraPathCodec.requireString;

/** 镜头集文件与相机路径并列存放，使用独立的严格 JSON 格式。拒绝未知字段和不支持的版本，以免手动编辑时误丢数据。 */
final class StillShotCodec {

    static final int VERSION = 1;

    private static final Set<String> ROOT_FIELDS = immutableSet("version", "shots");
    private static final Set<String> SHOT_FIELDS = immutableSet(
            "name", "x", "y", "z", "yaw", "pitch", "timeOfDay", "weather", "rtx", "proceduralClouds");
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    private StillShotCodec() {}

    /** 解析第 1 版镜头集。名称会直接用作文件名，因此忽略大小写后也必须唯一。 */
    static List<StillShot> parse(String json) {
        if (json == null) {
            throw new JsonParseException("镜头集的 JSON 数据不能为空");
        }
        final JsonElement parsed;
        try {
            parsed = new JsonParser().parse(json);
        } catch (RuntimeException e) {
            throw asJsonParseException("镜头集的 JSON 格式无效", e);
        }
        if (!parsed.isJsonObject()) {
            throw new JsonParseException("镜头集的根节点必须为对象");
        }
        JsonObject root = parsed.getAsJsonObject();
        rejectUnknownFields(root, ROOT_FIELDS, "镜头集的根节点");
        long version = requireLong(root, "version");
        if (version != VERSION) {
            throw new JsonParseException("不支持的镜头集版本：" + version);
        }
        JsonElement shotsElement = requireField(root, "shots");
        if (!shotsElement.isJsonArray()) {
            throw new JsonParseException("shots 必须为数组");
        }

        JsonArray array = shotsElement.getAsJsonArray();
        List<StillShot> shots = new ArrayList<>(array.size());
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < array.size(); i++) {
            JsonElement element = array.get(i);
            if (!element.isJsonObject()) {
                throw new JsonParseException("镜头 " + i + " 必须为对象");
            }
            JsonObject shot = element.getAsJsonObject();
            rejectUnknownFields(shot, SHOT_FIELDS, "镜头 " + i);
            try {
                StillShot parsedShot = new StillShot(
                        requireString(shot, "name"),
                        requireDouble(shot, "x"),
                        requireDouble(shot, "y"),
                        requireDouble(shot, "z"),
                        requireFloat(shot, "yaw"),
                        requireFloat(shot, "pitch"),
                        requireLong(shot, "timeOfDay"),
                        StillShot.Weather.fromWireName(requireString(shot, "weather")),
                        requireBoolean(shot, "rtx"),
                        requireBoolean(shot, "proceduralClouds"));
                if (!names.add(parsedShot.name().toLowerCase(Locale.ROOT))) {
                    throw new JsonParseException("镜头名称重复：" + parsedShot.name());
                }
                shots.add(parsedShot);
            } catch (IllegalArgumentException e) {
                throw asJsonParseException("无效的镜头 " + i, e);
            }
        }
        return shots;
    }

    /** 按版本 1 的格式输出带缩进的镜头集 JSON。 */
    static String toJson(List<StillShot> shots) {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        JsonArray array = new JsonArray();
        for (StillShot shot : shots) {
            JsonObject object = new JsonObject();
            object.addProperty("name", shot.name());
            object.addProperty("x", shot.x());
            object.addProperty("y", shot.y());
            object.addProperty("z", shot.z());
            object.addProperty("yaw", shot.yaw());
            object.addProperty("pitch", shot.pitch());
            object.addProperty("timeOfDay", shot.timeOfDay());
            object.addProperty("weather", shot.weather().wireName());
            object.addProperty("rtx", shot.rtxEnabled());
            object.addProperty("proceduralClouds", shot.proceduralClouds());
            array.add(object);
        }
        root.add("shots", array);
        return PRETTY_GSON.toJson(root);
    }

    private static boolean requireBoolean(JsonObject object, String name) {
        JsonElement element = requireField(object, name);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new JsonParseException(name + " 必须为布尔值");
        }
        return element.getAsBoolean();
    }
}
