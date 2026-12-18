/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 当进程工作目录与游戏目录不同时，在本地库加载前设置运行时支持的路径变量，保留进程原有设置。无法重定向的配置仍留在工作目录。 */
public final class RuntimeHome {
    /** 运行时使用 260 字符缓冲区，超长值会被静默视为未设置，必须提前检查。 */
    static final int MAX_VALUE_LENGTH = 259;

    private static final String USER_CONF = "user.conf";
    private static final String CRASH_DIR = "crash";

    private static final List<Location> LOCATIONS = List.of(
            Location.confFile("DXVK_CONFIG_FILE", "dxvk.conf"),
            Location.confFile("DXVK_RTX_CONFIG_FILE", "rtx.conf"),
            Location.directory("DEFAULT_MODS_DIR", "rtx-remix/mods"),
            Location.directory("DXVK_CAPTURE_PATH", "rtx-remix/captures"),
            Location.directory("DXVK_LOG_PATH", "rtx-remix/logs"),
            Location.directory("DXVK_STATE_CACHE_PATH", ""),
            Location.directory("DXVK_METRICS_PATH", ""),
            Location.directory("DXVK_AFTERMATH_DUMP_PATH", ""),
            Location.directory("DXVK_SCREENSHOT_PATH", "Screenshots"));

    private final Path home;
    private final Path workingDirectory;
    private final Map<String, String> environment;
    private final List<String> warnings;

    private RuntimeHome(
            Path home,
            Path workingDirectory,
            Map<String, String> environment,
            List<String> warnings) {
        this.home = home;
        this.workingDirectory = workingDirectory;
        this.environment = Collections.unmodifiableMap(environment);
        this.warnings = Collections.unmodifiableList(warnings);
    }

    /** 结合目标游戏目录、进程工作目录及启动时环境变量计算路径覆盖项。 */
    public static RuntimeHome resolve(
            Path home,
            Path workingDirectory,
            UnaryOperator<String> environment) {
        Path absoluteHome = home.toAbsolutePath().normalize();
        Path absoluteWorkingDirectory = workingDirectory.toAbsolutePath().normalize();
        Map<String, String> variables = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        if (!sameDirectory(absoluteHome, absoluteWorkingDirectory)) {
            for (Location location : LOCATIONS) {
                String existing = environment.apply(location.variable);
                if (existing != null && !existing.isEmpty()) {
                    continue;
                }
                String value = location.resolveIn(absoluteHome);
                String refusal = location.refusal(value);
                if (refusal != null) {
                    warnings.add(location.variable + " is left unset, so the runtime keeps "
                            + location.describe() + " in " + absoluteWorkingDirectory + ": " + refusal);
                    continue;
                }
                variables.put(location.variable, value);
            }
            if (Files.exists(absoluteHome.resolve(USER_CONF))) {
                warnings.add(absoluteHome.resolve(USER_CONF) + " is not read: the runtime reads "
                        + USER_CONF + " from the working directory, " + absoluteWorkingDirectory);
            }
        }
        return new RuntimeHome(absoluteHome, absoluteWorkingDirectory, variables, warnings);
    }

    public Path home() {
        return home;
    }

    public Path workingDirectory() {
        return workingDirectory;
    }

    /** 按固定顺序返回加载运行时前需要设置的变量。工作目录已等于游戏目录时无需设置。 */
    public Map<String, String> environment() {
        return environment;
    }

    /** JNI 桥接层写入崩溃文件的目录。 */
    public Path crashDirectory() {
        return home.resolve(CRASH_DIR);
    }

    /** 逐项列出仍在工作目录中解析的文件，供日志提示。 */
    public List<String> warnings() {
        return warnings;
    }

    private static boolean sameDirectory(Path first, Path second) {
        try {
            return Files.isSameFile(first, second);
        } catch (IOException e) {
            // 无法打开目录时退回到路径名比较。
            return first.equals(second);
        }
    }

    private static final class Location {
        final String variable;
        private final String relativePath;
        private final boolean commaSeparated;

        private Location(String variable, String relativePath, boolean commaSeparated) {
            this.variable = variable;
            this.relativePath = relativePath;
            this.commaSeparated = commaSeparated;
        }

        /** 此变量中的逗号会被运行时解释为多个配置文件的分隔符。 */
        static Location confFile(String variable, String relativePath) {
            return new Location(variable, relativePath, true);
        }

        static Location directory(String variable, String relativePath) {
            return new Location(variable, relativePath, false);
        }

        String resolveIn(Path home) {
            return relativePath.isEmpty() ? home.toString() : home.resolve(relativePath).toString();
        }

        String describe() {
            return relativePath.isEmpty() ? "those files" : relativePath;
        }

        /** 返回运行时可能误读该值的原因，值有效时返回空值。 */
        String refusal(String value) {
            if (value.length() > MAX_VALUE_LENGTH) {
                return "the path is longer than the " + MAX_VALUE_LENGTH
                        + " characters the runtime reads";
            }
            if (commaSeparated && value.indexOf(',') >= 0) {
                return "the runtime splits this variable at commas, and the path has one";
            }
            return null;
        }
    }
}
