/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检查加载器集成能够触达的共享内容保持客户端与服务端依赖分离。
 *
 * <p>方块位于同步注册表中，独立服务器上的加载器注册适配器也会加载这些共享类型，
 * 但服务器没有 {@code net.minecraft.client.*}。路径上任何一处引用客户端类，
 * 都可能在服务器注册时引发 {@code NoClassDefFoundError}。
 * 其他测试、{@code runClient} 和仅编译检查都不会覆盖这一环境。
 *
 * <p>这里读取编译后的类文件，直接扫描常量池。与反射相比，这种方法还能发现字段和方法
 * <em>描述符</em>中的引用，覆盖范围超出类初始化时恰好解析的那些引用，
 * 同时测试类路径上无需 Minecraft 类。
 */
class ServerSafetyTest {

    /**
     * 加载器注册适配器可触达的共享内容。
     *
     * <p>信标方块保存光束颜色，因此清单包含 {@code LightEntry$ColorOverride}。
     * 引用嵌套类型<em>不会</em>加载外部类，单独加入 {@code LightEntry} 仅作为额外保障。
     */
    private static final String[] SERVER_PATH_CLASSES = {
            "com.nvidia.rtxremix.minecraft.block.SpotLightBlock",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconAnimationMode",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconAxisState",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconPose",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenData",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenHandler",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconShapes",
            "com.nvidia.rtxremix.minecraft.block.CopperBeaconState",
            "com.nvidia.rtxremix.minecraft.light.OverridesItemLight",
            "com.nvidia.rtxremix.minecraft.light.LightEntry$ColorOverride",
            "com.nvidia.rtxremix.minecraft.light.LightEntry",
    };

    @Test
    void serverPathClassesReferenceNoClientClasses() {
        for (String className : SERVER_PATH_CLASSES) {
            assertFalse(referencesText(className, "net/minecraft/client"),
                    className + " references a net.minecraft.client class. It is loaded by the "
                            + "main entrypoint on dedicated servers, where those classes do not exist.");
        }
    }

    /**
     * 独立服务器不能加载通用客户端运行时，因此共享注册路径中的任何类都不得引用其名称。
     */
    @Test
    void serverPathClassesDoNotReferenceTheClientEntrypoint() {
        for (String className : SERVER_PATH_CLASSES) {
            assertFalse(referencesText(className, "minecraft/MinecraftClientRuntime"),
                    className + " references MinecraftClientRuntime, which is client-only. "
                            + "Move the dependency behind a loader registration adapter.");
        }
    }

    /** 先做一次正向检查，确认扫描能找到确实存在的引用。 */
    @Test
    void referencesTextDetectsAKnownReference() {
        assertTrue(referencesText("com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock",
                        "minecraft/block/SpotLightBlock"),
                "CopperBeaconBlock extends SpotLightBlock, so the scan should see it; "
                        + "if this fails the other assertions in this class are vacuous.");
    }

    /**
     * 若编译得到的 {@code className} 类文件中任意位置含 {@code needle}，则返回真。
     * 常量池直接以修改版 UTF-8 编码存储类名和描述符，因此可在整个类文件中搜索字节序列。
     */
    private static boolean referencesText(String className, String needle) {
        byte[] classBytes = readClassBytes(className);
        return indexOf(classBytes, needle.getBytes(StandardCharsets.UTF_8)) >= 0;
    }

    private static byte[] readClassBytes(String className) {
        String resource = "/" + className.replace('.', '/') + ".class";
        try (InputStream in = ServerSafetyTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "Could not find compiled class " + className
                    + ". If it was renamed or removed, update SERVER_PATH_CLASSES.");
            return in.readAllBytes();
        } catch (IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
