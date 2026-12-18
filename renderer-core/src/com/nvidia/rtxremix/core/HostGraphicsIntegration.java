/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.StartupInfo;

/** 宿主提供的图形接口。窗口、帧缓冲区与图形后端互操作由宿主实现，渲染器只管理场景和帧顺序。 */
public interface HostGraphicsIntegration extends AutoCloseable {
    /** 准备宿主窗口并返回本地运行时启动参数。 */
    StartupInfo prepareStartup();

    /** 本地 API 启动成功后连接宿主图形资源。 */
    void attach(RemixAPI api);

    /** 取得已提交帧中可供宿主读取的颜色输出。 */
    int acquireOutputTexture();

    /** 将可见输出与附加的宿主绘制阶段合成。 */
    void compositeOutput(int colorTexture, Runnable additionalHostPasses);

    /** 传递宿主帧缓冲区并显示待提交的本地帧。 */
    boolean present(RemixRendererSession session);

    /** 返回宿主可见的深度纹理，不可用时返回零。 */
    int depthTexture();

    /** 释放宿主管理的图形资源，保留本地运行时，待后续阶段关闭。 */
    @Override
    void close();
}
