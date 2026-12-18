/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.input;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.BiConsumer;
import java.util.function.ToIntBiFunction;

/** 管理游戏对 Remix 叠加界面的输入捕获。菜单可由游戏或运行时打开和关闭，以运行时解析后的可见性为准。 */
public final class RemixInputGate {
    private static final String VISIBILITY_OPTION = "rtx.showUI";
    private static final String HIDDEN_MENU = "0";
    /** 运行时读取接口返回的菜单隐藏标记。 */
    private static final byte[] RESOLVED_HIDDEN_MENU =
            (HIDDEN_MENU + '\0').getBytes(StandardCharsets.UTF_8);
    /** 本地写入后若连续指定帧数都未得到对应读数，记录警告并重新跟随运行时。 */
    public static final int OWN_WRITE_OVERDUE_FRAMES = 120;

    /** 模组可主动打开的原生菜单及对应的可见性配置值。 */
    public enum Menu {
        GRAPHICS_SETTINGS("1"),
        DEVELOPER("2");

        private final String visibilityValue;

        Menu(String visibilityValue) {
            this.visibilityValue = visibilityValue;
        }
    }

    public enum KeyDecision {
        PASS,
        BLOCK,
        TOGGLE_MENU
    }

    /** 本次观察到的菜单状态和相应的输入捕获变更。 */
    public enum VisibilityChange {
        NONE,
        /** 运行时自行显示了菜单，游戏需要开始让出输入。 */
        OPENED,
        /** 原生菜单已关闭，恢复游戏的输入处理。 */
        CLOSED,
        /** 配置写入长时间未生效，检查较高优先级的配置层是否覆盖了菜单状态。 */
        OWN_WRITE_OVERDUE
    }

    private boolean captureSessionOpen;
    /** 上次由模组写入的菜单状态是否仍在等待运行时确认。 */
    private boolean awaitingOwnWrite;
    /** 上次写入后连续未得到期望值的帧数。 */
    private int framesAwaitingOwnWrite;
    /** 复用读取结果接收器，避免逐帧读取可见性时在 Java 堆分配对象。 */
    private final byte[] resolvedVisibility = new byte[RESOLVED_HIDDEN_MENU.length];

    /** 判断是否允许游戏处理本次键盘事件。 */
    public KeyDecision onKey(
            boolean xKey, boolean pressed, boolean altDown, boolean controlDown) {
        boolean altX = pressed
                && xKey
                && altDown
                && !controlDown;
        if (captureSessionOpen) {
            return altX ? KeyDecision.TOGGLE_MENU : KeyDecision.BLOCK;
        }

        return altX ? KeyDecision.TOGGLE_MENU : KeyDecision.PASS;
    }

    public boolean isCaptureSessionOpen() {
        return captureSessionOpen;
    }

    /** 仅在原生菜单打开请求成功后接管输入，结束游戏内仍按住的按键和鼠标操作。 */
    public void open(Menu menu, BiConsumer<String, String> configWriter) {
        if (captureSessionOpen) {
            return;
        }
        configWriter.accept(VISIBILITY_OPTION, menu.visibilityValue);
        captureSessionOpen = true;
        awaitingOwnWrite = true;
        framesAwaitingOwnWrite = 0;
    }

    /** 即使隐藏菜单失败也要释放输入，防止玩家无法继续操作。 */
    public void close(BiConsumer<String, String> configWriter) {
        if (!captureSessionOpen) {
            return;
        }
        captureSessionOpen = false;
        awaitingOwnWrite = false;
        configWriter.accept(VISIBILITY_OPTION, HIDDEN_MENU);
        awaitingOwnWrite = true;
        framesAwaitingOwnWrite = 0;
    }

    /** 读取原生菜单可见性，按状态变化接管或释放输入，允许本地写入存在短暂延迟。 */
    public VisibilityChange followVisibility(ToIntBiFunction<String, byte[]> configReader) {
        int size = configReader.applyAsInt(VISIBILITY_OPTION, resolvedVisibility);
        boolean menuShown = size != resolvedVisibility.length
                || !Arrays.equals(resolvedVisibility, RESOLVED_HIDDEN_MENU);
        if (awaitingOwnWrite) {
            awaitingOwnWrite = menuShown != captureSessionOpen;
            if (!awaitingOwnWrite) {
                return VisibilityChange.NONE;
            }
            framesAwaitingOwnWrite++;
            if (framesAwaitingOwnWrite < OWN_WRITE_OVERDUE_FRAMES) {
                return VisibilityChange.NONE;
            }
            awaitingOwnWrite = false;
            return VisibilityChange.OWN_WRITE_OVERDUE;
        }
        if (menuShown == captureSessionOpen) {
            return VisibilityChange.NONE;
        }
        captureSessionOpen = menuShown;
        return menuShown ? VisibilityChange.OPENED : VisibilityChange.CLOSED;
    }
}
