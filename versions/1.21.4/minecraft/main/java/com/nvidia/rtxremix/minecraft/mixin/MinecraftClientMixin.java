/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRenderAccess;
import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import net.minecraft.client.Minecraft;
import net.minecraft.util.thread.BlockableEventLoop;
import com.nvidia.rtxremix.minecraft.RemixRenderer;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 连接客户端生命周期与各阶段的性能记录。 */
@Mixin(Minecraft.class)
public abstract class MinecraftClientMixin {
    private static final ThreadLocal<ProfileScope> rtxremix$renderScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$renderPhaseScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$tickScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$tickPhaseScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$preGamePrepScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$beginRenderTickScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$scheduledTasksScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$soundScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$displayPrepScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$mouseScope = new ThreadLocal<>();
    private static final ThreadLocal<ProfileScope> rtxremix$blitScope = new ThreadLocal<>();
    private static final ThreadLocal<Long> rtxremix$renderStartNanos = new ThreadLocal<>();

    @Inject(method = "run", at = @At("HEAD"))
    private void rtxremix$clientStarted(CallbackInfo ci) {
        MinecraftRuntime.LOGGER.info("Minecraft client started");
        MinecraftRuntime.onClientStarted((Minecraft) (Object) this);
    }

    @Inject(method = "runTick", at = @At("HEAD"))
    private void rtxremix$renderHead(boolean tick, CallbackInfo ci) {
        ProfileScope.beginFrame();
        rtxremix$renderStartNanos.set(System.nanoTime());
        rtxremix$openRenderScope();
        rtxremix$transitionRenderPhase("MinecraftClient.render.preGameRenderer");
        rtxremix$openScope(rtxremix$preGamePrepScope, "MinecraftClient.render.preGamePrep");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = MinecraftRenderAccess.ADVANCE_TIME
        ),
        require = 0
    )
    private void rtxremix$beforeBeginRenderTick(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$openScope(rtxremix$beginRenderTickScope, "MinecraftClient.render.beginRenderTick");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = MinecraftRenderAccess.ADVANCE_TIME,
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterBeginRenderTick(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"
        ),
        require = 0
    )
    private void rtxremix$beforeRunTasks(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        ProfileScope.beginClientTaskDrain("MinecraftClient", rtxremix$getTaskCount());
        rtxremix$openScope(rtxremix$scheduledTasksScope, "MinecraftClient.render.runTasks");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;runAllTasks()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterRunTasks(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V"
        ),
        require = 0
    )
    private void rtxremix$beforeSoundListener(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
        rtxremix$openScope(rtxremix$soundScope, "MinecraftClient.render.soundListener");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterSoundListener(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$soundScope);
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(I)V",
            remap = false
        ),
        require = 0
    )
    private void rtxremix$beforeDisplayPrep(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
        rtxremix$closeScope(rtxremix$soundScope);
        rtxremix$openScope(rtxremix$displayPrepScope, "MinecraftClient.render.displayPrep");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V"
        ),
        require = 0
    )
    private void rtxremix$beforeMouseTick(boolean tick, CallbackInfo ci) {
        rtxremix$openScope(rtxremix$mouseScope, "MinecraftClient.render.mouseTick");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterMouseTick(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$mouseScope);
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = MinecraftRenderAccess.RENDER_FRAME
        )
    )
    private void rtxremix$beforeGameRenderer(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
        rtxremix$closeScope(rtxremix$soundScope);
        rtxremix$closeScope(rtxremix$mouseScope);
        rtxremix$closeScope(rtxremix$displayPrepScope);
        rtxremix$transitionRenderPhase("MinecraftClient.render.gameRenderer");

        // 在原版创建世界渲染矩阵前应用交互或基准测试的相机姿态。
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer != null) {
            renderer.onMinecraftWorldRenderFrameStart((Minecraft) (Object) this, tick);
        }
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = MinecraftRenderAccess.RENDER_FRAME,
            shift = At.Shift.AFTER
        )
    )
    private void rtxremix$afterGameRenderer(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.postGameRenderer");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;unbindWrite()V"
        ),
        require = 0
    )
    private void rtxremix$beforeBlit(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
        rtxremix$closeScope(rtxremix$soundScope);
        rtxremix$closeScope(rtxremix$displayPrepScope);
        rtxremix$closeScope(rtxremix$mouseScope);
        rtxremix$openScope(rtxremix$blitScope, "MinecraftClient.render.blitFramebuffer");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterBlit(boolean tick, CallbackInfo ci) {
        rtxremix$closeScope(rtxremix$blitScope);
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay(Lcom/mojang/blaze3d/TracyFrameCapture;)V"
        )
    )
    private void rtxremix$beforeSwapBuffers(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.swapBuffers");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay(Lcom/mojang/blaze3d/TracyFrameCapture;)V",
            shift = At.Shift.AFTER
        )
    )
    private void rtxremix$afterSwapBuffers(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.frameLimit");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V",
            remap = false
        ),
        require = 0
    )
    private void rtxremix$beforeLimitDisplayFps(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.limitDisplayFPS");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V",
            shift = At.Shift.AFTER,
            remap = false
        ),
        require = 0
    )
    private void rtxremix$afterLimitDisplayFps(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.afterFrameLimit");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Ljava/lang/Thread;yield()V"
        )
    )
    private void rtxremix$beforeYield(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.yield");
    }

    @Inject(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Ljava/lang/Thread;yield()V",
            shift = At.Shift.AFTER
        )
    )
    private void rtxremix$afterYield(boolean tick, CallbackInfo ci) {
        rtxremix$transitionRenderPhase("MinecraftClient.render.postFrame");
    }

    // 运行时在呈现时已记录帧边界，此处重复记录会将一帧拆成两帧。
    @Inject(method = "runTick", at = @At("RETURN"))
    private void rtxremix$renderReturn(boolean tick, CallbackInfo ci) {
        rtxremix$closeRenderChildScopes();
        rtxremix$closeRenderPhase();
        rtxremix$closeRenderScope();
        Long startedAt = rtxremix$renderStartNanos.get();
        if (startedAt != null) {
            rtxremix$renderStartNanos.remove();
            long fullFrameNanos = System.nanoTime() - startedAt;
            ProfileScope.emitFrameLedger(fullFrameNanos);
            RemixRenderer renderer = MinecraftRuntime.renderer();
            if (renderer != null) {
                renderer.onMinecraftRenderFrameEnd(fullFrameNanos);
            }
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void rtxremix$tickHead(CallbackInfo ci) {
        if (ProfileScope.isDeepProfilingEnabled()) {
            rtxremix$tickScope.set(ProfileScope.begin("MinecraftClient.tick")
                    .plotOnClose("Java.MinecraftClient.tick.ms"));
        }
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Gui;tick(Z)V"
        ),
        require = 0
    )
    private void rtxremix$beforeHudTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.hud");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Gui;tick(Z)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterHudTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;pick(F)V"
        ),
        require = 0
    )
    private void rtxremix$beforeCrosshairTarget(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.crosshairTarget");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;pick(F)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterCrosshairTarget(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeInteractionTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.interactionManager");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterInteractionTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/TextureManager;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeTextureTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.textures");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/TextureManager;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterTextureTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;handleKeybinds()V"
        ),
        require = 0
    )
    private void rtxremix$beforeInputEvents(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.inputEvents");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;handleKeybinds()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterInputEvents(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeGameRendererTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.gameRenderer");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterGameRendererTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeWorldRendererTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.worldRenderer");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterWorldRendererTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V"
        ),
        require = 0
    )
    private void rtxremix$beforeWorldEntitiesTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.worldEntities");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterWorldEntitiesTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;tick(Ljava/util/function/BooleanSupplier;)V"
        ),
        require = 0
    )
    private void rtxremix$beforeWorldTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.world");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;tick(Ljava/util/function/BooleanSupplier;)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterWorldTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;animateTick(III)V"
        ),
        require = 0
    )
    private void rtxremix$beforeRandomBlockDisplayTicks(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.randomBlockDisplay");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;animateTick(III)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterRandomBlockDisplayTicks(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/particle/ParticleEngine;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeParticleManagerTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.particles");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/particle/ParticleEngine;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterParticleManagerTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundManager;tick(Z)V"
        ),
        require = 0
    )
    private void rtxremix$beforeSoundTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.sound");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundManager;tick(Z)V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterSoundTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/KeyboardHandler;tick()V"
        ),
        require = 0
    )
    private void rtxremix$beforeKeyboardTick(CallbackInfo ci) {
        rtxremix$openTickPhase("MinecraftClient.tick.keyboard");
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/KeyboardHandler;tick()V",
            shift = At.Shift.AFTER
        ),
        require = 0
    )
    private void rtxremix$afterKeyboardTick(CallbackInfo ci) {
        rtxremix$closeTickPhase();
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void rtxremix$tickReturn(CallbackInfo ci) {
        rtxremix$closeTickPhase();
        ProfileScope scope = rtxremix$tickScope.get();
        if (scope != null) {
            rtxremix$tickScope.remove();
            scope.close();
        }
    }

    @Inject(method = "close", at = @At("TAIL"))
    private void rtxremix$closeTail(CallbackInfo ci) {
        MinecraftRuntime.shutdownAfterMinecraftClose();
    }

    private static void rtxremix$transitionRenderPhase(String phaseName) {
        rtxremix$closeRenderPhase();
        // 将渲染流程分为首尾连续的计时区间。
        if (ProfileScope.isJavaScopeEnabled()) {
            rtxremix$renderPhaseScope.set(ProfileScope.begin(phaseName)
                    .plotOnClose("Java." + phaseName + ".ms"));
        }
    }

    private static void rtxremix$openRenderScope() {
        rtxremix$closeRenderScope();
        if (ProfileScope.isDeepProfilingEnabled()) {
            rtxremix$renderScope.set(ProfileScope.beginJfrOnly("MinecraftClient.render")
                    .plotOnClose("Java.MinecraftClient.render.ms"));
        }
    }

    private static void rtxremix$closeRenderScope() {
        ProfileScope scope = rtxremix$renderScope.get();
        if (scope != null) {
            rtxremix$renderScope.remove();
            scope.close();
        }
    }

    private static void rtxremix$closeRenderPhase() {
        ProfileScope scope = rtxremix$renderPhaseScope.get();
        if (scope != null) {
            rtxremix$renderPhaseScope.remove();
            scope.close();
        }
    }

    private static void rtxremix$openTickPhase(String phaseName) {
        rtxremix$closeTickPhase();
        if (ProfileScope.isDeepProfilingEnabled()) {
            rtxremix$tickPhaseScope.set(ProfileScope.begin(phaseName)
                    .plotOnClose("Java." + phaseName + ".ms"));
        }
    }

    private static void rtxremix$closeTickPhase() {
        ProfileScope scope = rtxremix$tickPhaseScope.get();
        if (scope != null) {
            rtxremix$tickPhaseScope.remove();
            scope.close();
        }
    }

    private static void rtxremix$openScope(ThreadLocal<ProfileScope> holder, String phaseName) {
        rtxremix$closeScope(holder);
        // 只有启用采样时才拼接曲线名称和创建计时区间，避免每帧分配。
        if (ProfileScope.isJavaScopeEnabled()) {
            holder.set(ProfileScope.begin(phaseName)
                    .plotOnClose("Java." + phaseName + ".ms"));
        }
    }

    private static void rtxremix$closeScope(ThreadLocal<ProfileScope> holder) {
        ProfileScope scope = holder.get();
        if (scope != null) {
            holder.remove();
            scope.close();
        }
    }

    private static void rtxremix$closeRenderChildScopes() {
        rtxremix$closeScope(rtxremix$preGamePrepScope);
        rtxremix$closeScope(rtxremix$beginRenderTickScope);
        rtxremix$closeScope(rtxremix$scheduledTasksScope);
        rtxremix$closeClientTaskDrain();
        rtxremix$closeScope(rtxremix$soundScope);
        rtxremix$closeScope(rtxremix$displayPrepScope);
        rtxremix$closeScope(rtxremix$mouseScope);
        rtxremix$closeScope(rtxremix$blitScope);
    }

    private int rtxremix$getTaskCount() {
        // 计数需要遍历整个任务队列，不采样时跳过。
        if (!ProfileScope.isClientTaskProfilingEnabled()) {
            return 0;
        }
        return ((BlockableEventLoop<?>)(Object)this).getPendingTasksCount();
    }

    private static void rtxremix$closeClientTaskDrain() {
        Minecraft client = Minecraft.getInstance();
        int taskCount = 0;
        if (client != null && ProfileScope.isClientTaskProfilingEnabled()) {
            taskCount = ((BlockableEventLoop<?>)client).getPendingTasksCount();
        }
        ProfileScope.endClientTaskDrain(taskCount);
    }
}
