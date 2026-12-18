/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.input.RemixOverlayInput;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.PreeditEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 用同一个输入会话处理快捷键、普通文本和输入法预编辑事件。 */
@Mixin(KeyboardHandler.class)
abstract class KeyboardMixin implements RemixOverlayInput.KeyboardAccess {
    @Shadow private long debugCrashKeyTime;
    @Shadow private long debugCrashKeyReportedTime;
    @Shadow private long debugCrashKeyReportedCount;
    @Shadow private boolean usedDebugKeyAsModifier;
    @Shadow private PreeditEvent lastPreeditEvent;

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void rtxremix$key(long handle, int action, KeyEvent event, CallbackInfo ci) {
        if (RemixOverlayInput.onKey(handle, action, event)) ci.cancel();
    }

    @Inject(method = {"charTyped", "textInput", "textEditing"}, at = @At("HEAD"), cancellable = true)
    private void rtxremix$text(CallbackInfo ci) {
        if (RemixOverlayInput.captured()) ci.cancel();
    }

    @Override
    public void rtxremix$resetKeyboard() {
        debugCrashKeyTime = -1L;
        debugCrashKeyReportedTime = -1L;
        debugCrashKeyReportedCount = -1L;
        usedDebugKeyAsModifier = false;
        lastPreeditEvent = null;
    }
}
