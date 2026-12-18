/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntBiFunction;
import net.minecraft.client.InputType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 在客户端线程上同步原生菜单和 SDL 输入状态。首次使用引导也由运行时自行打开。 */
public final class RemixOverlayInput {
    private static final Logger LOG = LoggerFactory.getLogger(RemixOverlayInput.class);
    private static RemixOverlayInput active;

    public interface KeyboardAccess {
        void rtxremix$resetKeyboard();
    }

    public interface MouseAccess {
        void rtxremix$finishMouseAction();
    }

    private final Minecraft client;
    private final RemixAPI api;
    private final Session session;
    private boolean restoreGrab;

    private RemixOverlayInput(Minecraft client, RemixAPI api) {
        this.client = client;
        this.api = api;
        // 方法引用随会话创建，逐帧读取复用同一接收器和输入门内的字节缓冲区。
        session = new Session(api::getConfigVariableResolved, api::setConfigVariable,
                this::takeInput, this::restoreInput);
    }

    public static void follow(Minecraft client, RemixAPI api) {
        if (active == null || active.client != client || active.api != api) {
            release();
            active = new RemixOverlayInput(client, api);
        }
        active.session.follow();
    }

    public static void release() {
        var current = active;
        active = null;
        if (current != null) current.session.close();
    }

    public static boolean open(RemixInputGate.Menu menu) {
        return active != null && active.session.open(menu);
    }

    public static boolean captured() {
        return active != null && active.session.gate.isCaptureSessionOpen();
    }

    public static boolean onKey(long window, int action, KeyEvent event) {
        return active != null && window != 0 && window == active.client.getWindow().handle()
                && active.session.onKey(action, event, MinecraftRuntime::openRemixMenu);
    }

    public static boolean blockGrab() {
        if (!captured()) return false;
        // 首次进入世界时，原生引导可能先于原版的首次锁定请求出现。
        active.restoreGrab = true;
        return true;
    }

    private void takeInput() {
        var mouse = client.mouseHandler;
        restoreGrab = mouse.isMouseGrabbed();
        try {
            KeyMapping.releaseAll();
            ((KeyboardAccess) client.keyboardHandler).rtxremix$resetKeyboard();
            ((MouseAccess) mouse).rtxremix$finishMouseAction();
        } finally {
            mouse.releaseMouse();
            // 26.4.1 切换到键盘导航时，SDL 还会独立隐藏系统光标。
            client.setLastInputType(InputType.MOUSE);
            mouse.setIgnoreFirstMove();
        }
    }

    private void restoreInput() {
        var mouse = client.mouseHandler;
        if (restoreGrab && client.level != null && client.isWindowActive()
                && client.gui.screen() == null && client.gui.overlay() == null) {
            mouse.grabMouse();
        } else if (client.isWindowActive()) {
            mouse.resyncMousePosition();
        }
        restoreGrab = false;
        // grabMouse 可能按物理键状态重新按下按键，菜单里按过的键不能触发游戏操作。
        KeyMapping.releaseAll();
        mouse.setIgnoreFirstMove();
    }

    static final class Session {
        private final RemixInputGate gate = new RemixInputGate();
        private final ToIntBiFunction<String, byte[]> read;
        private final BiConsumer<String, String> write;
        private final Runnable capture;
        private final Runnable restore;
        private boolean readError;

        Session(ToIntBiFunction<String, byte[]> read, BiConsumer<String, String> write,
                Runnable capture, Runnable restore) {
            this.read = read;
            this.write = write;
            this.capture = capture;
            this.restore = restore;
        }

        void follow() {
            RemixInputGate.VisibilityChange change;
            try {
                change = gate.followVisibility(read);
                readError = false;
            } catch (RemixException failure) {
                if (!readError) LOG.warn("无法读取 RTX Remix 菜单状态", failure);
                readError = true;
                return;
            }
            switch (change) {
                case OPENED -> capture.run();
                case CLOSED -> restore.run();
                case OWN_WRITE_OVERDUE -> LOG.warn("运行时未确认菜单状态，请检查上层配置中的 rtx.showUI");
                case NONE -> { }
            }
        }

        boolean onKey(int action, KeyEvent event, Consumer<RemixInputGate.Menu> openMenu) {
            boolean x = event.key() == InputConstants.KEY_X || event.shortcutKey() == InputConstants.KEYCODE_X;
            return switch (gate.onKey(x, action == InputConstants.PRESS && !event.repeat(),
                    event.hasAltDown(), event.hasControlDown())) {
                case PASS -> false;
                case BLOCK -> true;
                case TOGGLE_MENU -> {
                    if (gate.isCaptureSessionOpen()) close();
                    else openMenu.accept(RemixInputGate.Menu.DEVELOPER);
                    yield true;
                }
            };
        }

        boolean open(RemixInputGate.Menu menu) {
            if (gate.isCaptureSessionOpen()) return false;
            try {
                gate.open(menu, write);
            } catch (RemixException failure) {
                LOG.warn("无法打开 RTX Remix 菜单", failure);
                return false;
            }
            capture.run();
            return true;
        }

        void close() {
            if (!gate.isCaptureSessionOpen()) return;
            try {
                gate.close(write);
            } catch (RemixException failure) {
                LOG.warn("无法关闭 RTX Remix 菜单，已归还游戏输入", failure);
            } finally {
                restore.run();
            }
        }
    }
}
