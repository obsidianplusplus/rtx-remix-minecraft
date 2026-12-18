/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import java.util.regex.Pattern;

/**
 * 相机路径、镜头集和镜头都使用单个文件名。读写文件前，
 * 来自 JSON 的名称和聊天栏输入的名称都必须经过相同的校验。
 */
final class CameraNames {

    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern WINDOWS_RESERVED_PATTERN =
            Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?");

    static final String RULE =
            "名称须以英文字母或数字开头，可包含英文字母、数字、句点、下划线和短横线，长度为 1 至 128 个字符。请避开 Windows 设备名。";

    private CameraNames() {}

    /** 判断单个文件名在所有支持的平台上是否安全。 */
    static boolean isValid(String name) {
        return name != null
                && NAME_PATTERN.matcher(name).matches()
                && !WINDOWS_RESERVED_PATTERN.matcher(name).matches()
                && !name.equals(".")
                && !name.equals("..");
    }

    /** 判断文件名是否与 Windows 保留设备名冲突。 */
    static boolean isWindowsReserved(String name) {
        return WINDOWS_RESERVED_PATTERN.matcher(name).matches();
    }
}
