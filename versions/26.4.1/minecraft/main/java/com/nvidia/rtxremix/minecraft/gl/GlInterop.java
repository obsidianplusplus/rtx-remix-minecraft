/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.RemixBridge;
import com.nvidia.rtxremix.TextureFormat;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL21.GL_SRGB8_ALPHA8;
import static org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30.GL_R32F;
import static org.lwjgl.opengl.GL30.glDeleteFramebuffers;
import static org.lwjgl.opengl.GL45.*;

/**
 * 用同一对信号量将 Remix 颜色图和主深度图导入 OpenGL。
 */
public final class GlInterop {
    private static final Logger LOGGER = LoggerFactory.getLogger(GlInterop.class);
    private static final int[] NO_BUFFERS = new int[0];
    private static final float[] TRANSPARENT = {0.0f, 0.0f, 0.0f, 0.0f};

    private InteropImage colorImage = new InteropImage(true);
    private InteropImage depthImage = new InteropImage(false);
    private final long dxvkDoneSemaphoreHandle;
    private final long clientDoneSemaphoreHandle;
    private int vkDoneSemaphore;
    private int clientDoneSemaphore;
    private long clientDoneSemaphoreValue;
    private long lastWaitedVkDoneSemaphoreValue = -1;
    private int[] barrierTextures = new int[0];
    private int[] barrierLayouts = new int[0];

    public GlInterop(InteropInfo interopInfo) {
        if (invalidHandle(interopInfo.dxvkDoneSemaphore_Handle)
                || invalidHandle(interopInfo.clientDoneSemaphore_Handle)) {
            throw new IllegalArgumentException("Remix 返回了无效的 Win32 互操作信号量句柄");
        }
        drainStaleGlErrors();
        dxvkDoneSemaphoreHandle = interopInfo.dxvkDoneSemaphore_Handle;
        clientDoneSemaphoreHandle = interopInfo.clientDoneSemaphore_Handle;
        vkDoneSemaphore = importVulkanSemaphore(
                dxvkDoneSemaphoreHandle, "dxvkDoneSemaphore_Handle");
        try {
            clientDoneSemaphore = importVulkanSemaphore(
                    clientDoneSemaphoreHandle, "clientDoneSemaphore_Handle");
        } catch (RuntimeException | Error failure) {
            glDeleteSemaphoresEXT(vkDoneSemaphore);
            throw failure;
        }
    }

    private static boolean invalidHandle(long handle) {
        return handle == 0L || handle == -1L;
    }

    private int importVulkanSemaphore(long win32Handle, String debugName) {
        int semaphore = RemixBridge.openglCreateSemaphoresNV();
        try {
            checkGlError("glCreateSemaphoresNV " + debugName);
            if (semaphore == 0) {
                throw new IllegalStateException("无法创建 OpenGL 信号量 " + debugName);
            }
            int result = RemixBridge.openglSemaphoreParameterivNV(
                    semaphore,
                    RemixBridge.GL_SEMAPHORE_TYPE_NV,
                    RemixBridge.GL_SEMAPHORE_TYPE_TIMELINE_NV);
            checkGlError("glSemaphoreParameterivNV " + debugName);
            if (result != 0) {
                throw new IllegalStateException("无法配置时间线信号量 " + debugName);
            }
            glImportSemaphoreWin32HandleEXT(
                    semaphore, GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, win32Handle);
            checkGlError("glImportSemaphoreWin32HandleEXT " + debugName);
            return semaphore;
        } catch (RuntimeException | Error failure) {
            if (semaphore != 0) glDeleteSemaphoresEXT(semaphore);
            throw failure;
        }
    }

    public boolean recreateImagesIf(InteropInfo info) {
        validateSemaphoreHandles(info);
        int colorFormat = checkedFormat(info.imageMemory_Handle, info.allocationSize,
                info.width, info.height, info.interopImageFormat);
        int depthFormat = checkedFormat(info.depthImageMemory_Handle, info.depthAllocationSize,
                info.depthWidth, info.depthHeight, info.interopDepthImageFormat);
        boolean colorChanged = !colorImage.matches(info.imageMemory_Handle, info.allocationSize,
                info.width, info.height, colorFormat);
        boolean depthChanged = !depthImage.matches(info.depthImageMemory_Handle, info.depthAllocationSize,
                info.depthWidth, info.depthHeight, depthFormat);
        if (!colorChanged && !depthChanged) return false;

        // 调整窗口大小时两个图像可能分两次导入。全部就绪后再替换屏障中的纹理名。
        InteropImage color = colorChanged ? new InteropImage(true) : colorImage;
        InteropImage depth = depthChanged ? new InteropImage(false) : depthImage;
        try {
            if (colorChanged) color.load(info.imageMemory_Handle, info.allocationSize, info.width,
                    info.height, colorFormat, GL_LINEAR, "颜色");
            if (depthChanged) depth.load(info.depthImageMemory_Handle, info.depthAllocationSize,
                    info.depthWidth, info.depthHeight, depthFormat, GL_NEAREST, "深度");
        } catch (RuntimeException | Error failure) {
            if (colorChanged) color.destroy();
            if (depthChanged) depth.destroy();
            throw failure;
        }
        // glFlush 只提交指令。释放旧共享显存前等待最后一帧读取完成，稳态帧不等待。
        if ((colorChanged && colorImage.available()) || (depthChanged && depthImage.available())) {
            glFinish();
        }
        if (colorChanged) colorImage.destroy();
        if (depthChanged) depthImage.destroy();
        colorImage = color;
        depthImage = depth;
        rebuildBarrierArrays();
        lastWaitedVkDoneSemaphoreValue = -1;
        return true;
    }

    /** 深度图可能暂时不存在，此时其格式字段没有定义。 */
    static int checkedFormat(long handle, long bytes, int width, int height, int format) {
        if (invalidHandle(handle)) return 0;
        if (bytes <= 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Remix 共享图像的显存大小或尺寸无效");
        }
        return glInternalFormat(format);
    }

    public void waitForVk(InteropInfo info) {
        validateSemaphoreHandles(info);
        if (info.dxvkDoneSemaphore_ValueToWait == lastWaitedVkDoneSemaphoreValue) {
            return;
        }
        if (info.dxvkDoneSemaphore_ValueToWait < lastWaitedVkDoneSemaphoreValue) {
            throw new IllegalStateException(
                    "同一 Vulkan 完成信号量的时间线值发生回退："
                            + info.dxvkDoneSemaphore_ValueToWait + "，原值为 "
                            + lastWaitedVkDoneSemaphoreValue);
        }
        drainStaleGlErrors();
        int result = RemixBridge.openglSemaphoreParameterui64vEXT(
                vkDoneSemaphore,
                RemixBridge.GL_TIMELINE_SEMAPHORE_VALUE_NV,
                info.dxvkDoneSemaphore_ValueToWait);
        checkGlError("glSemaphoreParameterui64vNV(wait)");
        if (result != 0) {
            throw new IllegalStateException("无法设置 Vulkan 完成信号量的值");
        }
        glWaitSemaphoreEXT(
                vkDoneSemaphore, NO_BUFFERS, barrierTextures, barrierLayouts);
        checkGlError("glWaitSemaphoreEXT");
        lastWaitedVkDoneSemaphoreValue = info.dxvkDoneSemaphore_ValueToWait;
    }

    private void validateSemaphoreHandles(InteropInfo info) {
        if (info.dxvkDoneSemaphore_Handle != dxvkDoneSemaphoreHandle
                || info.clientDoneSemaphore_Handle != clientDoneSemaphoreHandle) {
            throw new IllegalStateException(
                    "Remix 在会话期间更换了互操作信号量");
        }
    }

    public void signalDone() {
        long next = clientDoneSemaphoreValue + 1;
        int result = RemixBridge.openglSemaphoreParameterui64vEXT(
                clientDoneSemaphore,
                RemixBridge.GL_TIMELINE_SEMAPHORE_VALUE_NV,
                next);
        checkGlError("glSemaphoreParameterui64vNV(signal)");
        if (result != 0) {
            throw new IllegalStateException("无法设置客户端完成信号量的值");
        }
        glSignalSemaphoreEXT(
                clientDoneSemaphore, NO_BUFFERS, barrierTextures, barrierLayouts);
        checkGlError("glSignalSemaphoreEXT");
        glFlush();
        clientDoneSemaphoreValue = next;
    }

    /**
     * 按实际源帧缓冲尺寸复制，窗口改变时游戏和共享纹理可能短暂不同步。
     * 清空透明度，避免运行时编译着色器时将未写入的上一帧误当成新画面。
     */
    public void copyFromFramebuffer(int sourceFbo, int sourceWidth, int sourceHeight) {
        drainStaleGlErrors();
        if (!colorImage.available()) {
            return;
        }
        int destinationFbo = colorImage.framebuffer();
        // 原版会在不同绘制目标上独立设置颜色掩码。临时改动第零个目标后按原值恢复，
        // 防止下一帧与 RenderPearl 缓存的状态不一致。界面遗留的裁剪框不得截断整帧复制。
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            boolean srgb = glIsEnabled(GL_FRAMEBUFFER_SRGB);
            try {
                if (scissor) glDisablei(GL_SCISSOR_TEST, 0);
                if (srgb) glDisable(GL_FRAMEBUFFER_SRGB);
                glBlitNamedFramebuffer(sourceFbo, destinationFbo,
                        0, 0, sourceWidth, sourceHeight,
                        0, 0, colorImage.width, colorImage.height,
                        GL_COLOR_BUFFER_BIT, GL_NEAREST);
                checkGlError("glBlitNamedFramebuffer");
                glColorMaski(0, false, false, false, true);
                glClearNamedFramebufferfv(destinationFbo, GL_COLOR, 0, TRANSPARENT);
                checkGlError("glClearNamedFramebufferfv");
            } finally {
                glColorMaski(0, mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                if (srgb) glEnable(GL_FRAMEBUFFER_SRGB);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
            }
        }
    }

    public int getTexture() {
        return colorImage.texture;
    }

    public int getDepthTexture() {
        return depthImage.texture;
    }

    public int getVkDoneSemaphore() {
        return vkDoneSemaphore;
    }

    public int getClientDoneSemaphore() {
        return clientDoneSemaphore;
    }

    public long getClientDoneSemaphoreValue() {
        return clientDoneSemaphoreValue;
    }

    public void destroy() {
        if (colorImage.available() || depthImage.available()) glFinish();
        colorImage.destroy();
        depthImage.destroy();
        if (vkDoneSemaphore != 0) {
            glDeleteSemaphoresEXT(vkDoneSemaphore);
            vkDoneSemaphore = 0;
        }
        if (clientDoneSemaphore != 0) {
            glDeleteSemaphoresEXT(clientDoneSemaphore);
            clientDoneSemaphore = 0;
        }
        barrierTextures = new int[0];
        barrierLayouts = new int[0];
        lastWaitedVkDoneSemaphoreValue = -1;
        LOGGER.info("已释放 OpenGL 互操作资源");
    }

    private void rebuildBarrierArrays() {
        int count = (colorImage.available() ? 1 : 0) + (depthImage.available() ? 1 : 0);
        barrierTextures = new int[count];
        barrierLayouts = new int[count];
        int index = 0;
        if (colorImage.available()) {
            barrierTextures[index] = colorImage.texture;
            barrierLayouts[index++] = GL_LAYOUT_GENERAL_EXT;
        }
        if (depthImage.available()) {
            barrierTextures[index] = depthImage.texture;
            barrierLayouts[index] = GL_LAYOUT_GENERAL_EXT;
        }
    }

    private static int glInternalFormat(int remixFormat) {
        return switch (remixFormat) {
            case TextureFormat.RGBA8_UNORM, TextureFormat.BGRA8_UNORM -> GL_RGBA8;
            case TextureFormat.RGBA8_SRGB, TextureFormat.BGRA8_SRGB -> GL_SRGB8_ALPHA8;
            case TextureFormat.R32_SFLOAT -> GL_R32F;
            default -> throw new IllegalArgumentException(
                    "不支持的 Remix 共享纹理格式：" + remixFormat);
        };
    }

    /** 每组互操作调用只在入口清除旧错误，避免把外部错误误报为图像导入失败。 */
    private void drainStaleGlErrors() {
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // 消耗之前遗留的错误。
        }
    }

    private void checkGlError(String operation) {
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            throw new IllegalStateException(
                    "OpenGL 调用失败：" + operation + ": 0x" + Integer.toHexString(error));
        }
    }

    private final class InteropImage {
        private final boolean color;
        private long memoryHandle;
        private long allocationBytes;
        private int memoryObject;
        private int texture;
        private int width;
        private int height;
        private int internalFormat;
        private int destinationFbo;

        private InteropImage(boolean color) {
            this.color = color;
        }

        private boolean matches(long handle, long bytes, int w, int h, int format) {
            if (invalidHandle(handle)) return !available();
            return available() && memoryHandle == handle && allocationBytes == bytes
                    && width == w && height == h && internalFormat == format;
        }

        private void load(long newMemoryHandle, long allocationSize, int newWidth, int newHeight,
                          int internalFormat, int filter, String debugName) {
            if (invalidHandle(newMemoryHandle)) return;
            allocationBytes = allocationSize;
            memoryHandle = newMemoryHandle;
            width = newWidth;
            height = newHeight;
            this.internalFormat = internalFormat;
            try {
                drainStaleGlErrors();
                memoryObject = glCreateMemoryObjectsEXT();
                // 运行时为每张图像独立分配显存。必须先设置专用标志，导入后参数即被锁定。
                glMemoryObjectParameteriEXT(
                        memoryObject, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
                checkGlError("glMemoryObjectParameteriEXT(" + debugName + ")");
                glImportMemoryWin32HandleEXT(
                        memoryObject,
                        allocationSize,
                        GL_HANDLE_TYPE_OPAQUE_WIN32_EXT,
                        newMemoryHandle);
                checkGlError("glImportMemoryWin32HandleEXT(" + debugName + ")");

                texture = glCreateTextures(GL_TEXTURE_2D);
                glTextureStorageMem2DEXT(
                        texture, 1, internalFormat, width, height, memoryObject, 0);
                glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, filter);
                glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, filter);
                glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                checkGlError("glTextureStorageMem2DEXT(" + debugName + ")");
            } catch (RuntimeException exception) {
                destroy();
                throw exception;
            }

            LOGGER.info(
                    "已导入共享图像 {}，纹理 {}，尺寸 {}×{}",
                    debugName,
                    texture,
                    width,
                    height);
        }

        private int framebuffer() {
            if (!color) {
                throw new IllegalStateException("共享深度图不能作为颜色目标");
            }
            if (destinationFbo == 0) {
                destinationFbo = glCreateFramebuffers();
                glNamedFramebufferTexture(destinationFbo, GL_COLOR_ATTACHMENT0, texture, 0);
                checkGlError("glNamedFramebufferTexture");
                if (glCheckNamedFramebufferStatus(destinationFbo, GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                    throw new IllegalStateException("Remix 共享颜色帧缓冲区不完整");
                }
            }
            return destinationFbo;
        }

        private boolean available() {
            return memoryObject != 0 && texture != 0;
        }

        private void destroy() {
            if (destinationFbo != 0) {
                glDeleteFramebuffers(destinationFbo);
                destinationFbo = 0;
            }
            if (texture != 0) {
                glDeleteTextures(texture);
                texture = 0;
            }
            if (memoryObject != 0) {
                glDeleteMemoryObjectsEXT(memoryObject);
                memoryObject = 0;
            }
            memoryHandle = 0;
            allocationBytes = 0;
            width = 0;
            height = 0;
            internalFormat = 0;
        }
    }
}
