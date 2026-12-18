/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.DirectoryRuntimePayload;
import com.nvidia.rtxremix.core.RemixRendererSession;
import com.nvidia.rtxremix.core.ShippedPayloadHistory;
import com.nvidia.rtxremix.minecraft.gl.MinecraftOpenGlGraphicsIntegration;
import com.nvidia.rtxremix.minecraft.input.RemixInputGate;
import com.nvidia.rtxremix.minecraft.input.RemixOverlayInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PreferredGraphicsApi;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Locale;

/** 由加载器指定目录，宿主的窗口、资源和世界都就绪后再接管呈现。 */
public final class MinecraftRuntime {
    private static final Logger LOG = LoggerFactory.getLogger(MinecraftRuntime.class);
    private static RemixRendererSession awaitingWindowClose;
    private static boolean enabled = true;
    private static boolean ready;
    private static boolean capturing;
    private static String diagnosis = "正在等待模组初始化";
    private static Path home;
    private static String version;
    private static String loader;
    private static RemixRenderer active;

    private MinecraftRuntime() {}

    public static PreferredGraphicsApi preferredBackend(PreferredGraphicsApi requested) {
        if (requested == PreferredGraphicsApi.DEFAULT && System.getProperty("os.name").startsWith("Windows")) {
            return PreferredGraphicsApi.OPENGL;
        }
        return requested;
    }

    public static void install(Path directory, Path nativeRoot, String modVersion, String loaderId) {
        home = directory.toAbsolutePath().normalize();
        version = modVersion;
        loader = loaderId;
        if (!System.getProperty("os.name").startsWith("Windows")) {
            diagnosis = "此版本仅支持 Windows";
            return;
        }
        if (nativeRoot == null) {
            diagnosis = "安装包缺少原生组件，请用中文安装向导安装完整版本";
            LOG.warn(diagnosis);
            return;
        }
        try {
            DirectoryRuntimePayload.install(nativeRoot, home, version,
                    DirectoryRuntimePayload.detectPlatformSdkDir(System.getProperty("os.arch")),
                    ShippedPayloadHistory.loadBundled(), new DirectoryRuntimePayload.Reporter() {
                        @Override public void info(String text) { LOG.info(text); }
                        @Override public void warn(String text) { LOG.warn(text); }
                        @Override public void error(String text) { LOG.error(text); }
                    });
            ready = true;
            diagnosis = "原生组件已准备，等待进入世界";
            LOG.info("RTX Remix 客户端已加载，Minecraft 26.4.1，加载器 {}，构建 {}", loader, version);
        } catch (Exception failure) {
            fail(failure);
        }
    }

    public static void begin(Minecraft client) {
        capturing = false;
        if (!ready || client.getWindow().isIconified()) return;
        try {
            boolean world = enabled && client.level != null && client.gameRenderer.gameRenderState().shouldRenderLevel;
            if (!world) {
                RemixOverlayInput.release();
                if (active != null) active.leave();
                return;
            }
            if (active == null) {
                active = new RemixRenderer(new MinecraftOpenGlGraphicsIntegration());
                active.open(home, version, loader);
                diagnosis = "渲染器已初始化，SDK 可用";
                LOG.info("RTX Remix 26.4.1 已连接 RenderPearl OpenGL 和 SDL3 窗口");
            }
            capturing = active.beginWorld(client);
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
        }
    }

    public static void cameraEffects(Matrix4fc effects) {
        if (capturing) active.cameraEffects(effects);
    }

    public static Transform cameraToWorld() {
        return capturing ? active.cameraPose.cameraToWorld : null;
    }

    public static void render(GameRenderer renderer) {
        if (!capturing) return;
        try {
            active.render(renderer);
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
        } finally {
            capturing = false;
        }
    }

    public static boolean present() {
        if (active == null) return false;
        try {
            return active.present();
        } catch (RuntimeException | LinkageError failure) {
            fail(failure);
            return false;
        }
    }

    static boolean handles(String message) {
        return message.equalsIgnoreCase("/rtx") ||
                (message.length() > 4 && message.regionMatches(true, 0, "/rtx", 0, 4)
                        && Character.isWhitespace(message.charAt(4)));
    }

    public static boolean command(String message, boolean remember) {
        String input = message.strip();
        if (!handles(input)) return false;
        var chat = Minecraft.getInstance().gui.hud.getChat();
        if (remember) chat.addRecentChat(input);
        String reply = switch (input.substring(4).strip().toLowerCase(Locale.ROOT)) {
            case "", "status" -> "RTX Remix 26.4.1 · " + diagnosis + (active == null ? "" : active.status())
                    + (enabled ? "" : " · 已关闭");
            case "on" -> {
                enabled = true;
                yield ready ? "已开启 RTX 渲染，等待下一帧。" : diagnosis;
            }
            case "off" -> {
                enabled = false;
                yield "已关闭 RTX 渲染，恢复原版世界。";
            }
            case "settings" -> openRemixMenu(RemixInputGate.Menu.GRAPHICS_SETTINGS)
                    ? "已打开 RTX Remix 图形设置。" : "请先进入世界并开启 RTX 渲染。";
            default -> "可用命令为 /rtx status、/rtx on、/rtx off 和 /rtx settings。";
        };
        chat.addClientSystemMessage(Component.literal(reply));
        return true;
    }

    public static boolean openRemixMenu(RemixInputGate.Menu menu) {
        return active != null && enabled && RemixOverlayInput.open(menu);
    }

    private static void fail(Throwable error) {
        diagnosis = error instanceof MinecraftOpenGlGraphicsIntegration.GraphicsUnavailable
                ? error.getMessage() : "RTX 初始化或渲染失败，已回退到原版。请检查游戏日志";
        LOG.error(diagnosis, error);
        close();
    }

    public static void close() {
        RemixOverlayInput.release();
        ready = false;
        capturing = false;
        RemixRenderer current = active;
        active = null;
        if (current != null) {
            try {
                current.close();
            } finally {
                awaitingWindowClose = current.detachSession();
            }
        }
    }

    /** Windows 在窗口销毁期间仍会分发消息，必须保留原生窗口回调直至 SDL 返回。 */
    public static void afterWindowClose() {
        var session = awaitingWindowClose;
        awaitingWindowClose = null;
        if (session == null) return;
        try {
            session.shutdown();
            LOG.info("SDL 窗口已销毁，RTX Remix 原生运行时已关闭");
        } catch (RuntimeException | LinkageError error) {
            LOG.warn("关闭 RTX Remix 原生运行时失败", error);
        }
    }
}
