/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 运行时载入前必须从进程命令行清除的账号参数，防止写入崩溃转储。 */
public final class LauncherAccountOptions {
    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            "--username",
            "--accessToken",
            "--uuid",
            "--xuid",
            "--clientId"));

    private LauncherAccountOptions() {
    }
}
