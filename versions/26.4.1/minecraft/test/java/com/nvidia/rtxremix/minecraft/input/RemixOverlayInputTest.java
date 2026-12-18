/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.nvidia.rtxremix.RemixException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.input.KeyEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用 26.4.1 的 SDL 键盘事件，原生读写和鼠标切换用可观察的回调代替。 */
class RemixOverlayInputTest {
    private static final KeyEvent ALT_X = x(InputConstants.MOD_ALT, false);
    private static final KeyEvent CTRL_ALT_X = x(InputConstants.MOD_CONTROL | InputConstants.MOD_ALT, false);
    private static final KeyEvent A = new KeyEvent(InputConstants.KEY_A, InputConstants.KEYCODE_A, 0, false);
    private final List<String> events = new ArrayList<>();
    private char visible = '0';
    private boolean failWrite;
    private final RemixOverlayInput.Session session = new RemixOverlayInput.Session(
            (name, buffer) -> {
                assertEquals("rtx.showUI", name);
                buffer[0] = (byte) visible;
                buffer[1] = 0;
                return 2;
            },
            (name, value) -> {
                assertEquals("rtx.showUI", name);
                if (failWrite) throw new RemixException("模拟菜单写入失败");
                events.add(value);
            },
            () -> events.add("释放鼠标"),
            () -> events.add("恢复输入"));

    @Test
    void firstUseGuideReleasesMouseOnFirstVisibleFrameAndRestoresOnce() {
        visible = '3';
        session.follow();
        assertEquals(List.of("释放鼠标"), events);
        assertTrue(press(A));
        assertTrue(session.onKey(InputConstants.RELEASE, A, session::open));

        session.follow();
        visible = '1';
        session.follow();
        assertFalse(session.open(RemixInputGate.Menu.DEVELOPER));
        visible = '0';
        session.follow();
        session.follow();
        assertFalse(press(A));
        assertEquals(List.of("释放鼠标", "恢复输入"), events);
    }

    @Test
    void altXUsesOneOpenRequestAndIgnoresRepeatReleaseAndControl() {
        assertFalse(press(CTRL_ALT_X));
        assertFalse(press(x(0, false)));
        assertFalse(session.onKey(InputConstants.RELEASE, ALT_X, session::open));
        assertTrue(press(ALT_X));
        assertTrue(press(x(InputConstants.MOD_ALT, true)));
        assertTrue(session.onKey(InputConstants.RELEASE, ALT_X, session::open));
        assertTrue(press(CTRL_ALT_X));
        session.follow();
        assertTrue(press(A));
        assertEquals(List.of("2", "释放鼠标"), events);

        visible = '2';
        session.follow();
        assertTrue(press(ALT_X));
        session.follow();
        assertFalse(press(A));
        assertEquals(List.of("2", "释放鼠标", "0", "恢复输入"), events);
    }

    @Test
    void shortcutRespectsKeyboardLayoutAndRuntimeRefusal() {
        KeyEvent logicalX = new KeyEvent(InputConstants.KEY_A, InputConstants.KEYCODE_X,
                InputConstants.MOD_ALT, false);
        var requests = new ArrayList<RemixInputGate.Menu>();
        assertTrue(session.onKey(InputConstants.PRESS, logicalX, requests::add));
        assertEquals(List.of(RemixInputGate.Menu.DEVELOPER), requests);
        assertTrue(events.isEmpty());
        assertFalse(press(A));
    }

    @Test
    void leavingWorldAfterSettingsCommandClosesOnlyOnce() {
        assertTrue(session.open(RemixInputGate.Menu.GRAPHICS_SETTINGS));
        session.close();
        session.close();
        assertFalse(press(A));
        assertEquals(List.of("1", "释放鼠标", "0", "恢复输入"), events);
    }

    @Test
    void writeFailureNeverLeavesInputCaptured() {
        failWrite = true;
        assertFalse(session.open(RemixInputGate.Menu.GRAPHICS_SETTINGS));
        assertFalse(press(A));
        assertTrue(events.isEmpty());
        visible = '3';
        session.follow();
        session.close();
        assertFalse(press(A));
        assertEquals(List.of("释放鼠标", "恢复输入"), events);
    }

    private boolean press(KeyEvent event) {
        return session.onKey(InputConstants.PRESS, event, session::open);
    }

    private static KeyEvent x(int modifiers, boolean repeat) {
        return new KeyEvent(InputConstants.KEY_X, InputConstants.KEYCODE_X, modifiers, repeat);
    }
}
