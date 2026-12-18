/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

public class InteropInfo {
    /** 信号量的 Win32 HANDLE，DXVK 的 Vulkan 后端写完后发出信号。 */
    public long dxvkDoneSemaphore_Handle;
    /** Remix 完成渲染后通知的时间线值，glWaitSemaphoreEXT 应等待此值。 */
    public long dxvkDoneSemaphore_ValueToWait;
    /** 信号量的 Win32 HANDLE，客户端写完后发出信号。 */
    public long clientDoneSemaphore_Handle;
    /** 图像内存的 Win32 HANDLE，供客户端图形 API 导入。 */
    public long imageMemory_Handle;
    /** 共享图像内存的字节数。 */
    public long allocationSize;
    /** 图像宽度，单位为像素。 */
    public int width;
    /** 图像高度，单位为像素。 */
    public int height;
    /** 彩色图像采用的 Remix 纹理格式，由客户端映射到自身图形 API 的对应格式。 */
    public int interopImageFormat;
    /** 只读主深度图像内存的 Win32 HANDLE。 */
    public long depthImageMemory_Handle;
    /** 共享深度图像内存的字节数。 */
    public long depthAllocationSize;
    /** 主深度图像宽度，单位为像素。 */
    public int depthWidth;
    /** 主深度图像高度，单位为像素。 */
    public int depthHeight;
    /** 主深度图像格式。 */
    public int interopDepthImageFormat;

    public InteropInfo() {}
}

