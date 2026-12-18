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
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 严格校验相机路径 JSON。每个路径点都必须带有绝对毫秒值 timeMs，未知字段一律拒绝。保留协议中的 catmull-rom 标识以兼容既有路径文件。 */
final class CameraPathCodec {

    static final int VERSION = 1;
    static final String INTERPOLATION = "catmull-rom";

    private static final Set<String> ROOT_FIELDS = immutableSet(
            "version", "interpolation", "waypoints");
    private static final Set<String> WAYPOINT_FIELDS =
            immutableSet("timeMs", "x", "y", "z", "yaw", "pitch", "timeOfDay");
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    private CameraPathCodec() {}

    static Set<String> immutableSet(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    /** 解析并校验版本 1 的相机路径。结构无效或版本不支持时抛出 JSON 解析异常。 */
    static CameraPath parse(String json) {
        if (json == null) {
            throw new JsonParseException("相机路径的 JSON 数据不能为空");
        }

        final JsonElement parsed;
        try {
            parsed = new JsonParser().parse(json);
        } catch (RuntimeException e) {
            throw asJsonParseException("相机路径的 JSON 格式无效", e);
        }

        if (!parsed.isJsonObject()) {
            throw new JsonParseException("相机路径的根节点必须是对象");
        }
        JsonObject root = parsed.getAsJsonObject();
        rejectUnknownFields(root, ROOT_FIELDS, "相机路径的根节点");

        long version = requireLong(root, "version");
        if (version != VERSION) {
            throw new JsonParseException("不支持的相机路径版本：" + version);
        }

        String interpolation = requireString(root, "interpolation");
        if (!INTERPOLATION.equals(interpolation)) {
            throw new JsonParseException("不支持的相机路径插值方式：" + interpolation);
        }

        JsonElement waypointElement = requireField(root, "waypoints");
        if (!waypointElement.isJsonArray()) {
            throw new JsonParseException("waypoints 必须为数组");
        }

        JsonArray waypointArray = waypointElement.getAsJsonArray();
        List<CameraPath.Waypoint> waypoints = new ArrayList<>(waypointArray.size());
        for (int i = 0; i < waypointArray.size(); i++) {
            JsonElement element = waypointArray.get(i);
            if (!element.isJsonObject()) {
                throw new JsonParseException("路径点 " + i + " 必须为对象");
            }

            JsonObject waypoint = element.getAsJsonObject();
            rejectUnknownFields(waypoint, WAYPOINT_FIELDS, "路径点 " + i);
            Long timeOfDay = waypoint.has("timeOfDay")
                    ? requireLong(waypoint, "timeOfDay")
                    : null;

            try {
                waypoints.add(new CameraPath.Waypoint(
                        requireLong(waypoint, "timeMs"),
                        requireDouble(waypoint, "x"),
                        requireDouble(waypoint, "y"),
                        requireDouble(waypoint, "z"),
                        requireFloat(waypoint, "yaw"),
                        requireFloat(waypoint, "pitch"),
                        timeOfDay
                ));
            } catch (IllegalArgumentException e) {
                throw asJsonParseException("无效的路径点 " + i, e);
            }
        }

        try {
            return new CameraPath(waypoints);
        } catch (IllegalArgumentException e) {
            throw asJsonParseException("相机路径无效", e);
        }
    }

    /** 按版本 1 的格式输出带缩进的路径 JSON。 */
    static String toJson(CameraPath path) {
        Objects.requireNonNull(path, "path");

        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.addProperty("interpolation", INTERPOLATION);

        JsonArray waypoints = new JsonArray();
        for (CameraPath.Waypoint waypoint : path.waypoints()) {
            JsonObject object = new JsonObject();
            object.addProperty("timeMs", waypoint.timeMs());
            object.addProperty("x", waypoint.x());
            object.addProperty("y", waypoint.y());
            object.addProperty("z", waypoint.z());
            object.addProperty("yaw", waypoint.yaw());
            object.addProperty("pitch", waypoint.pitch());
            if (waypoint.timeOfDay() != null) {
                object.addProperty("timeOfDay", waypoint.timeOfDay());
            }
            waypoints.add(object);
        }
        root.add("waypoints", waypoints);
        return PRETTY_GSON.toJson(root);
    }

    static JsonElement requireField(JsonObject object, String name) {
        if (!object.has(name) || object.get(name).isJsonNull()) {
            throw new JsonParseException("缺少必填字段：" + name);
        }
        return object.get(name);
    }

    static long requireLong(JsonObject object, String name) {
        JsonPrimitive primitive = requireNumber(object, name);
        try {
            return new BigDecimal(primitive.getAsString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw asJsonParseException(name + " 必须为整数", e);
        }
    }

    static double requireDouble(JsonObject object, String name) {
        JsonPrimitive primitive = requireNumber(object, name);
        final double value;
        try {
            value = primitive.getAsDouble();
        } catch (NumberFormatException e) {
            throw asJsonParseException(name + " 必须为数字", e);
        }
        if (!Double.isFinite(value)) {
            throw new JsonParseException(name + " 必须为有限数值");
        }
        return value;
    }

    static float requireFloat(JsonObject object, String name) {
        double value = requireDouble(object, name);
        if (value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new JsonParseException(name + " 超出单精度浮点数范围");
        }
        return (float) value;
    }

    static JsonPrimitive requireNumber(JsonObject object, String name) {
        JsonElement element = requireField(object, name);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new JsonParseException(name + " 必须为数字");
        }
        return element.getAsJsonPrimitive();
    }

    static String requireString(JsonObject object, String name) {
        JsonElement element = requireField(object, name);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new JsonParseException(name + " 必须为字符串");
        }
        return element.getAsString();
    }

    static void rejectUnknownFields(JsonObject object, Set<String> allowed, String context) {
        for (String field : object.keySet()) {
            if (!allowed.contains(field)) {
                throw new JsonParseException(context + "包含不支持的字段：" + field);
            }
        }
    }

    static JsonParseException asJsonParseException(String message, RuntimeException cause) {
        // 保留字段和路径点的中文校验详情，解析器的原始诊断通过异常链写入日志。
        if (cause instanceof JsonParseException parse && !(cause instanceof com.google.gson.JsonSyntaxException)) {
            return parse;
        }
        if (cause instanceof IllegalArgumentException && !(cause instanceof NumberFormatException)) {
            return new JsonParseException(message + "：" + cause.getMessage(), cause);
        }
        return new JsonParseException(message, cause);
    }
}
