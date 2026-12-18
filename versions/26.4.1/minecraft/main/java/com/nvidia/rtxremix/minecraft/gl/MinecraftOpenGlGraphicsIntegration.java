/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.PresentInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.core.HostGraphicsIntegration;
import com.nvidia.rtxremix.core.RemixRendererSession;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** RenderPearl 的 Windows OpenGL 宿主。原版 Vulkan 后端没有可用于导入共享图像的 OpenGL 上下文。 */
public final class MinecraftOpenGlGraphicsIntegration implements HostGraphicsIntegration {
    private static final Logger LOGGER = LoggerFactory.getLogger(MinecraftOpenGlGraphicsIntegration.class);

    private final RenderPearlFramebuffer framebuffer = new RenderPearlFramebuffer();
    private RemixAPI api;
    private GlInterop interop;

    @Override
    public StartupInfo prepareStartup() {
        RenderSystem.assertOnRenderThread();
        var device = RenderSystem.tryGetDevice();
        requireOpenGl(device == null ? null : device.getDeviceInfo().backendName());
        if (Platform.get() != Platform.WINDOWS) {
            throw new GraphicsUnavailable("RTX Remix 需要 Windows 版 OpenGL 外部显存共享支持。");
        }
        // RenderPearl 启动时可能仍在用隐藏的设备窗口。始终从游戏的 SDL 窗口查询真正的 HWND。
        long window = Minecraft.getInstance().getWindow().handle();
        int properties = window == 0 ? 0 : SDLVideo.SDL_GetWindowProperties(window);
        long hwnd = properties == 0 ? 0 : SDLProperties.SDL_GetPointerProperty(
                properties, SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
        requireWindow(hwnd);
        if (SDLVideo.SDL_GL_GetCurrentContext() == 0L) {
            throw new GraphicsUnavailable("渲染线程未绑定 OpenGL 上下文，无法共享 RTX Remix 画面。");
        }
        GLCapabilities caps;
        try {
            caps = GL.getCapabilities();
        } catch (IllegalStateException failure) {
            throw new GraphicsUnavailable("无法读取 OpenGL 功能，请检查显卡驱动。", failure);
        }
        if (!caps.OpenGL44) {
            throw new GraphicsUnavailable("RTX Remix 需要 OpenGL 4.4 或更高版本，请检查显卡和驱动。");
        }
        requireInteropExtensions(caps.GL_EXT_memory_object && caps.GL_EXT_memory_object_win32,
                caps.GL_EXT_semaphore && caps.GL_EXT_semaphore_win32, caps.GL_NV_timeline_semaphore);
        if (!caps.OpenGL45 && !caps.GL_ARB_direct_state_access) {
            throw new GraphicsUnavailable("显卡缺少 OpenGL 4.5 直接状态访问功能，请更新显卡驱动。");
        }
        applyRequestedWindowPosition(window);
        return StartupInfo.builder()
                .hwnd(hwnd)
                .forceNoVkSwapchain(false)
                .interopImage(true)
                .useRemixOwnedChildWindow(true)
                .build();
    }

    static void requireOpenGl(String backend) {
        if (!"OpenGL".equalsIgnoreCase(backend)) {
            throw new GraphicsUnavailable("当前图形后端不支持 RTX Remix。请将图形后端切换为 OpenGL 并重启游戏，"
                    + "或添加游戏参数 --graphicsBackend OPENGL。");
        }
    }

    static void requireWindow(long hwnd) {
        if (hwnd == 0L || hwnd == -1L) {
            throw new GraphicsUnavailable("无法从 SDL 获取游戏窗口的 Windows 句柄。");
        }
    }

    static void requireInteropExtensions(boolean memory, boolean semaphore, boolean timeline) {
        if (!timeline) {
            throw new GraphicsUnavailable("当前 OpenGL 显卡不支持 GL_NV_timeline_semaphore，"
                    + "请将游戏使用的 javaw.exe 设为使用高性能 NVIDIA 显卡。");
        }
        if (!memory || !semaphore) {
            throw new GraphicsUnavailable("当前 OpenGL 显卡不支持 Win32 外部内存或信号量扩展。");
        }
    }

    private static void applyRequestedWindowPosition(long window) {
        String requested = System.getenv("RTXREMIX_WINDOW_POS");
        if (requested == null || requested.isBlank()) return;
        String[] coordinates = requested.split(",", -1);
        try {
            if (coordinates.length == 2 && SDLVideo.SDL_SetWindowPosition(window,
                    Integer.parseInt(coordinates[0].trim()), Integer.parseInt(coordinates[1].trim()))) return;
        } catch (NumberFormatException ignored) {
            // 窗口坐标不影响共享图像接入。
        }
        LOGGER.warn("无法应用 RTXREMIX_WINDOW_POS 指定的窗口位置：{}", requested);
    }

    @Override
    public void attach(RemixAPI api) {
        RenderSystem.assertOnRenderThread();
        if (this.api != null) throw new IllegalStateException("宿主图形接口已连接");
        try {
            framebuffer.initialize(gameColor());
            interop = new GlInterop(api.dxvkGetInteropInfo());
            this.api = api;
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw new GraphicsUnavailable("无法建立 OpenGL 与 RTX Remix 的共享画面，请确认游戏使用独立显卡。", failure);
        }
    }

    private static GpuTexture gameColor() {
        return Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture();
    }

    @Override
    public int acquireOutputTexture() {
        RenderSystem.assertOnRenderThread();
        if (interop == null) throw new IllegalStateException("宿主图形接口尚未连接");
        InteropInfo info = api.dxvkGetInteropInfo();
        interop.recreateImagesIf(info);
        interop.waitForVk(info);
        return interop.getTexture();
    }

    @Override
    public void compositeOutput(int colorTexture, Runnable additionalHostPasses) {
        RenderSystem.assertOnRenderThread();
        if (colorTexture == 0) return;
        framebuffer.attach(gameColor());
        framebuffer.draw(colorTexture);
        additionalHostPasses.run();
    }

    @Override
    public boolean present(RemixRendererSession session) {
        RenderSystem.assertOnRenderThread();
        if (interop == null) return false;
        // 菜单帧也要将界面交给子窗口。已合成世界的帧会复用同一提交和等待值。
        session.ensureSubmitted();
        int texture = acquireOutputTexture();
        if (texture != 0) {
            framebuffer.attach(gameColor());
            framebuffer.copyTo(interop);
        }
        interop.signalDone();
        PresentInfo info = new PresentInfo();
        info.hwndOverride = 0;
        info.skipVulkanSwapchain = 0;
        info.interopFlipY = 1;
        info.clientDoneSemaphore_ValueToWait = interop.getClientDoneSemaphoreValue();
        info.disableCpuWaitForExternalSemaphores = 0;
        session.present(info);
        return texture != 0;
    }

    @Override
    public int depthTexture() {
        return interop == null ? 0 : interop.getDepthTexture();
    }

    @Override
    public void close() {
        try {
            framebuffer.close();
        } finally {
            if (interop != null) interop.destroy();
            interop = null;
            api = null;
        }
    }

    /** 供客户端显示的简体中文兼容性提示，原始异常留给诊断日志。 */
    public static final class GraphicsUnavailable extends IllegalStateException {
        private GraphicsUnavailable(String message) {
            super(message);
        }

        private GraphicsUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
