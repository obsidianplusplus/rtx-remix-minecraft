/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 呈现信息结构。
 */
public class PresentInfo {
    public long hwndOverride; // 可为 NULL。
    public int skipVulkanSwapchain;
    public int interopFlipY;
    public long clientDoneSemaphore_ValueToWait;
    public int disableCpuWaitForExternalSemaphores;

    public PresentInfo() {}
}
