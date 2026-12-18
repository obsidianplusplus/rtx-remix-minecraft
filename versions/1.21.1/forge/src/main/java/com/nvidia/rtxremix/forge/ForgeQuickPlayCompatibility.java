/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraftforge.common.loot.LootModifierManager;

/**
 * 快速进入存档可能跳过首次重载，导致生物死亡时找不到战利品修饰器。
 * 仅在管理器缺失时补做初始化，正常从标题画面进入时沿用原对象。
 */
public final class ForgeQuickPlayCompatibility {
    private static final String INTERNAL_HANDLER =
            "net.minecraftforge.common.ForgeInternalHandler";
    private static final Field LOOT_MODIFIER_MANAGER_FIELD =
            findStaticField(INTERNAL_HANDLER, LootModifierManager.class);

    private ForgeQuickPlayCompatibility() {
    }

    public static void ensureLootModifiersReady(MinecraftServer server) {
        Field managerField = LOOT_MODIFIER_MANAGER_FIELD;
        if (managerField == null) {
            MinecraftRuntime.LOGGER.warn(
                    "当前 Forge 的战利品修饰器存储结构不兼容，无法为快速进入世界补充初始化");
            return;
        }
        LootModifierManager existing = readManager(managerField);
        if (initializeIfMissing(
                existing,
                () -> loadLootModifiers(server),
                manager -> publishManager(managerField, manager))) {
            MinecraftRuntime.LOGGER.info(
                    "已为快速进入世界初始化 Forge 战利品修饰器");
        }
    }

    private static LootModifierManager loadLootModifiers(MinecraftServer server) {
        MinecraftRuntime.LOGGER.warn(
                "服务器启动前尚未初始化 Forge 战利品修饰器，正在加载缺失的资源");
        // Forge 51 只提供 RegistryAccess 构造器，Forge 52 会将它转发给 Provider 构造器。
        LootModifierManager manager = new LootModifierManager(server.registryAccess());
        PreparableReloadListener.PreparationBarrier barrier =
                new PreparableReloadListener.PreparationBarrier() {
                    @Override
                    public <T> CompletableFuture<T> wait(T prepared) {
                        return CompletableFuture.completedFuture(prepared);
                    }
                };
        CompletableFuture<Void> reload = manager.reload(
                barrier,
                server.getResourceManager(),
                InactiveProfiler.INSTANCE,
                InactiveProfiler.INSTANCE,
                Util.backgroundExecutor(),
                server);
        server.managedBlock(reload::isDone);
        reload.join();
        return manager;
    }

    private static LootModifierManager readManager(Field field) {
        try {
            return (LootModifierManager) field.get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(
                    "无法读取 Forge 的战利品修饰器管理器", e);
        }
    }

    private static void publishManager(Field field, LootModifierManager manager) {
        try {
            field.set(null, manager);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(
                    "无法写入 Forge 的战利品修饰器管理器", e);
        }
    }

    static Field findStaticField(String ownerName, Class<?> fieldType) {
        final Class<?> owner;
        try {
            owner = Class.forName(ownerName, false,
                    ForgeQuickPlayCompatibility.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }

        Field match = null;
        for (Field field : owner.getDeclaredFields()) {
            if (field.getType() != fieldType
                    || !Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            if (match != null || !field.trySetAccessible()) {
                return null;
            }
            match = field;
        }
        return match;
    }

    static <T> boolean initializeIfMissing(
            T existing, Supplier<T> load, Consumer<T> publish) {
        if (existing != null) {
            return false;
        }
        publish.accept(load.get());
        return true;
    }
}
