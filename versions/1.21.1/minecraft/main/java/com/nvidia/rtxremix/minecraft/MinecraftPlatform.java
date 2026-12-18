/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.core.HostGraphicsIntegration;
import java.nio.file.Path;
import java.util.Objects;

/** 加载器负责的文件目录及元数据查询接口。 */
public final class MinecraftPlatform {
    public static final String RESOURCE_NAMESPACE = "rtx-remix-renderer";

    public interface Services {
        Path gameDirectory();

        Path configDirectory();

        Path modRoot();

        String modVersion();

        String loaderId();

        /** 正式产物中的加载器元数据路径。 */
        String metadataResource();

        /** 创建当前加载器选定的宿主图形接口。 */
        HostGraphicsIntegration createGraphicsIntegration();
    }

    private static volatile Services services;

    private MinecraftPlatform() {
    }

    public static void install(Services value) {
        Objects.requireNonNull(value, "value");
        synchronized (MinecraftPlatform.class) {
            if (services != null && services != value) {
                throw new IllegalStateException("Minecraft platform services already installed");
            }
            services = value;
        }
    }

    public static Services services() {
        Services value = services;
        if (value == null) {
            throw new IllegalStateException("Minecraft platform services are not installed");
        }
        return value;
    }
}
