/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 标识本模组及其构建来源的运行时崩溃报告标签。 */
public final class CrashReportTags {
    public static final String OPTION = "rtx.crashReporting.sentryTags";

    private static final String GAME = "rtx-remix-minecraft";
    /** 构建版本由模组版本、构建时间、提交标识与工作区状态组成。 */
    private static final Pattern BUILD_VERSION =
            Pattern.compile("(.+)-\\d{12}-([0-9a-f]{7,40}(?:-dirty)?)");
    /** 运行时只接受符合格式的值，其他键值对会被忽略。 */
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9._+-]{1,64}");

    private CrashReportTags() {
    }

    /** 根据加载器元数据中的模组版本及构建信息生成报告标签。 */
    public static String optionValue(String modVersion, String minecraftVersion, String loaderId) {
        StringBuilder value = new StringBuilder();
        append(value, "game", GAME);
        Matcher build = BUILD_VERSION.matcher(modVersion == null ? "" : modVersion);
        if (build.matches()) {
            append(value, "version", build.group(1));
            append(value, "commit", build.group(2));
        } else {
            append(value, "version", modVersion);
        }
        append(value, "mc_version", minecraftVersion);
        append(value, "loader", loaderId);
        return value.toString();
    }

    private static void append(StringBuilder option, String key, String value) {
        if (value == null || !VALUE.matcher(value).matches()) {
            return;
        }
        if (option.length() > 0) {
            option.append(';');
        }
        option.append(key).append('=').append(value);
    }
}
