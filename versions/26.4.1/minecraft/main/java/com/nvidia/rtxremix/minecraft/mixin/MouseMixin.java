/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import com.nvidia.rtxremix.minecraft.input.RemixOverlayInput;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.util.SmoothDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 原生窗口仍接收 SDL 事件，菜单可见时不再把同一事件交给原版。 */
@Mixin(MouseHandler.class)
abstract class MouseMixin implements RemixOverlayInput.MouseAccess {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private SmoothDouble smoothTurnX;
    @Shadow @Final private SmoothDouble smoothTurnY;
    @Shadow private MouseButtonInfo activeButton;
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;
    @Shadow public abstract void onButton(long handle, MouseButtonInfo button, int action);
    @Unique private boolean rtxremix$releasing;

    @Override
    public void rtxremix$finishMouseAction() {
        accumulatedDX = accumulatedDY = 0;
        smoothTurnX.reset();
        smoothTurnY.reset();
        if (activeButton == null) return;
        // 将正在进行的拖拽交还原版收尾，只允许本次合成的松开操作通过。
        rtxremix$releasing = true;
        try {
            onButton(minecraft.getWindow().handle(), activeButton, InputConstants.RELEASE);
        } finally {
            rtxremix$releasing = false;
        }
    }

    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void rtxremix$button(long handle, MouseButtonInfo button, int action, CallbackInfo ci) {
        if (RemixOverlayInput.captured() && !(rtxremix$releasing
                && button == activeButton && action == InputConstants.RELEASE)) ci.cancel();
    }

    @Inject(method = {"onMove", "onScroll", "onDrop", "refreshMouseState"}, at = @At("HEAD"), cancellable = true)
    private void rtxremix$movement(CallbackInfo ci) {
        if (RemixOverlayInput.captured()) ci.cancel();
    }

    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void rtxremix$lock(CallbackInfo ci) {
        if (RemixOverlayInput.blockGrab()) ci.cancel();
    }

    @Inject(method = "onInputTypeChanged", at = @At("HEAD"), cancellable = true)
    private void rtxremix$cursor(InputType type, CallbackInfo ci) {
        if (RemixOverlayInput.captured() && type.isKeyboard()) ci.cancel();
    }

    // 原版每帧仍根据坐标绘制悬停提示。只屏蔽当前鼠标位置，不改变通用的坐标换算方法。
    @Inject(method = {"getScaledXPos(Lcom/mojang/blaze3d/platform/Window;)D",
            "getScaledYPos(Lcom/mojang/blaze3d/platform/Window;)D"}, at = @At("HEAD"), cancellable = true)
    private void rtxremix$screenPosition(CallbackInfoReturnable<Double> cir) {
        if (RemixOverlayInput.captured() && !rtxremix$releasing) cir.setReturnValue(-Double.MAX_VALUE);
    }
}
