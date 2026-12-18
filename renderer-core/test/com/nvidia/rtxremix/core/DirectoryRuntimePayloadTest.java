/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectoryRuntimePayloadTest {

    /**
     * 在 extractIfNeeded 返回前删除已停用的 SDK。游戏的守护线程可能仍在清理，
     * 此时如果 JUnit 同时删除 {@code @TempDir}，Windows 下两次删除会相互干扰。
     */
    private static final Executor INLINE_CLEANUP = Runnable::run;

    private static final ShippedPayloadHistory NO_HISTORY = history();

    private static final String WATER_CONF = "rtx-remix/mods/minecraft-logic/confs/water.conf";

    private static final String READ_FAILURE = "bundled file became unreadable";

    @ParameterizedTest
    @CsvSource({
            "aarch64, remix-sdk-arm64",
            "amd64, remix-sdk-win64",
            "x86_64, remix-sdk-win64",
            "ppc64le, remix-sdk-win64"
    })
    void detectedArchitecturesResolveToTheirSdkDirectories(String arch, String expectedDirectory) {
        assertEquals(expectedDirectory, DirectoryRuntimePayload.detectPlatformSdkDir(arch));
    }

    @Test
    void buildMarkerCombinesTheVersionAndTheArch() {
        assertEquals(
            "0.9.0-202604191459-8f2ab12|remix-sdk-win64",
            DirectoryRuntimePayload.buildMarker("0.9.0-202604191459-8f2ab12", "remix-sdk-win64")
        );
    }

    @Test
    void markerMatchesAcceptsAnIdenticalMarker() {
        String m = "0.9.0-202604191459-8f2ab12|remix-sdk-win64";
        assertTrue(DirectoryRuntimePayload.markerMatches(m, m));
    }

    @Test
    void markerMatchesRejectsADifferentVersion() {
        assertFalse(DirectoryRuntimePayload.markerMatches(
            "0.9.0-202604191459-8f2ab12|remix-sdk-win64",
            "0.9.0-202604191500-8f2ab12|remix-sdk-win64"
        ));
    }

    @Test
    void extractTreeWithoutAKeptCountReplacesExistingFiles(@TempDir Path tmp) throws IOException {
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("d3d9.dll"), "shipped");
        Files.writeString(dst.resolve("d3d9.dll"), "stale");

        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();
        DirectoryRuntimePayload.extractTree(src, dst, files, bytes);

        // 这部分文件归模组所有，始终以随包发布的副本为准。
        assertEquals("shipped", Files.readString(dst.resolve("d3d9.dll")));
        assertEquals(1, files.get());
    }

    @Test
    void extractAuthorTreePreservesAuthoredEditsAndAddsNewFiles(@TempDir Path tmp) throws IOException {
        // 光照作者在原地编辑游戏环境配置，每次构建都会使版本标记过期。
        // 重新解压时必须保留作者的调整，同时补齐尚未安装的配置。
        Path src = Files.createDirectories(tmp.resolve("src/confs/zones"));
        Path dst = Files.createDirectories(tmp.resolve("dst/confs/zones"));
        Files.writeString(src.resolve("cave.conf"), "shipped default");
        Files.writeString(src.resolve("swamp.conf"), "newly shipped profile");
        Files.writeString(dst.resolve("cave.conf"), "author's hand-tuned values");

        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();
        AtomicInteger kept = new AtomicInteger();
        DirectoryRuntimePayload.extractAuthorTree(tmp.resolve("src"), tmp.resolve("dst"), "rtx-remix", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE,
                Files::newInputStream, files, bytes, kept);

        assertEquals("author's hand-tuned values", Files.readString(dst.resolve("cave.conf")));
        assertEquals("newly shipped profile", Files.readString(dst.resolve("swamp.conf")));
        assertEquals(1, kept.get());
        assertEquals(1, files.get());
    }

    @Test
    void extractAuthorTreeRestoresADeletedFileToItsShippedDefault(@TempDir Path tmp) throws IOException {
        // 文档说明的恢复方式是删除文件后重新启动，取回随包发布的版本。
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("water.conf"), "shipped default");

        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();
        AtomicInteger kept = new AtomicInteger();
        DirectoryRuntimePayload.extractAuthorTree(src, dst, "rtx-remix", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE,
                Files::newInputStream, files, bytes, kept);

        assertEquals("shipped default", Files.readString(dst.resolve("water.conf")));
        assertEquals(0, kept.get());
    }

    @Test
    void anInterruptedUpdateLeavesTheUneditedDefaultForARetryToReplace(@TempDir Path tmp) throws IOException {
        // 不完整的正式文件与任何发布版都不匹配。此后每次启动都会把它当作作者的修改，
        // 导致更新一直无法完成。
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("cave.conf"), "current cave");
        Files.writeString(src.resolve("water.conf"), "current water");
        Files.writeString(dst.resolve("cave.conf"), "author's cave");
        Files.writeString(dst.resolve("water.conf"), "previous water");
        ShippedPayloadHistory history = history(line(tmp, "previous water", "rtx-remix/water.conf"));
        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();
        AtomicInteger kept = new AtomicInteger();

        IOException failure = assertThrows(IOException.class, () -> DirectoryRuntimePayload.extractAuthorTree(
                src, dst, "rtx-remix", history, DirectoryRuntimePayload.Reporter.NONE,
                DirectoryRuntimePayloadTest::openFailingPartway, files, bytes, kept));

        assertEquals(READ_FAILURE, failure.getMessage());
        assertEquals("previous water", Files.readString(dst.resolve("water.conf")));
        assertEquals("author's cave", Files.readString(dst.resolve("cave.conf")));
        assertEquals(List.of("cave.conf", "water.conf"), fileNames(dst),
                "the staging file must not outlive the failure");
        assertEquals(0, files.get());

        DirectoryRuntimePayload.extractAuthorTree(src, dst, "rtx-remix", history,
                DirectoryRuntimePayload.Reporter.NONE, Files::newInputStream, files, bytes, kept);

        assertEquals("current water", Files.readString(dst.resolve("water.conf")));
        assertEquals("author's cave", Files.readString(dst.resolve("cave.conf")));
        assertEquals(List.of("cave.conf", "water.conf"), fileNames(dst));
        assertEquals(1, files.get());
    }

    @Test
    void anInterruptedFirstWriteLeavesNoFileForLaterLaunchesToKeep(@TempDir Path tmp) throws IOException {
        // 首次补写缺失文件也走同一条路径，写到一半的副本同样会被当作作者的修改保留。
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("swamp.conf"), "newly shipped profile");
        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();
        AtomicInteger kept = new AtomicInteger();

        IOException failure = assertThrows(IOException.class, () -> DirectoryRuntimePayload.extractAuthorTree(
                src, dst, "rtx-remix", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE,
                DirectoryRuntimePayloadTest::openFailingPartway, files, bytes, kept));

        assertEquals(READ_FAILURE, failure.getMessage());
        assertEquals(List.of(), fileNames(dst));

        DirectoryRuntimePayload.extractAuthorTree(src, dst, "rtx-remix", NO_HISTORY,
                DirectoryRuntimePayload.Reporter.NONE, Files::newInputStream, files, bytes, kept);

        assertEquals("newly shipped profile", Files.readString(dst.resolve("swamp.conf")));
        assertEquals(List.of("swamp.conf"), fileNames(dst));
        assertEquals(0, kept.get());
    }

    @Test
    void aMoveBlockedForEveryRetryLeavesTheLiveFileAndNoStagingFile(@TempDir Path tmp) throws IOException {
        // 如果其他程序一直占用正式文件，超过重试的等待时间，复制成功后仍可能移动失败。
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("water.conf"), "current water");
        Files.writeString(dst.resolve("water.conf"), "previous water");
        List<Long> waits = new ArrayList<>();

        // java.io 打开文件时不共享删除权限，因此流关闭之前 Windows 不允许替换该文件。
        try (InputStream holder = new FileInputStream(dst.resolve("water.conf").toFile())) {
            assertThrows(IOException.class, () -> DirectoryRuntimePayload.writeThroughStaging(
                    src.resolve("water.conf"), dst.resolve("water.conf"), Files::newInputStream, waits::add,
                    DirectoryRuntimePayload.Reporter.NONE));
        }

        assertEquals(DirectoryRuntimePayload.RENAME_RETRY_DELAYS_MS.length, waits.size());
        assertEquals("previous water", Files.readString(dst.resolve("water.conf")));
        assertEquals(List.of("water.conf"), fileNames(dst), "the staging file must not outlive the failure");

        DirectoryRuntimePayload.writeThroughStaging(
                src.resolve("water.conf"), dst.resolve("water.conf"), Files::newInputStream, waits::add,
                DirectoryRuntimePayload.Reporter.NONE);

        assertEquals("current water", Files.readString(dst.resolve("water.conf")));
        assertEquals(List.of("water.conf"), fileNames(dst));
    }

    @Test
    void aFailedWriteDeletesNothingInsideAFolderHoldingTheStagingName(@TempDir Path tmp) throws IOException {
        // 写入失败时只能移除暂存路径上的临时文件。目录树属于作者，不能清除同名目录中的内容。
        Path src = Files.createDirectories(tmp.resolve("src"));
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        Files.writeString(src.resolve("water.conf"), "current water");
        Path folder = Files.createDirectories(dst.resolve("water.conf.staging"));
        Files.writeString(folder.resolve("notes.txt"), "author's notes");

        assertThrows(IOException.class, () -> DirectoryRuntimePayload.writeThroughStaging(
                src.resolve("water.conf"), dst.resolve("water.conf"), Files::newInputStream, millis -> { },
                DirectoryRuntimePayload.Reporter.NONE));

        assertEquals("author's notes", Files.readString(folder.resolve("notes.txt")));
        assertFalse(Files.exists(dst.resolve("water.conf")));
    }

    @Test
    void aVersionChangeUpdatesAConfStillHoldingAnEarlierShippedDefault(@TempDir Path tmp) throws IOException {
        // 问题 #20 要求发布新版配置时，未修改过旧版默认值的安装也能收到更新。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path waterConf = Files.createDirectories(gameDir.resolve("rtx-remix/mods/minecraft-logic/confs"))
                .resolve("water.conf");
        Files.writeString(waterConf, "previous release's water");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                history(line(tmp, "previous release's water", WATER_CONF)), DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped water", Files.readString(waterConf));
    }

    @Test
    void aVersionChangeKeepsAConfThatMatchesNoShippedVersion(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path waterConf = Files.createDirectories(gameDir.resolve("rtx-remix/mods/minecraft-logic/confs"))
                .resolve("water.conf");
        Files.writeString(waterConf, "previous release's water, retuned by the author");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                history(line(tmp, "previous release's water", WATER_CONF)), DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("previous release's water, retuned by the author", Files.readString(waterConf));
    }

    @Test
    void aShippedVersionOfAnotherFileDoesNotMakeAConfReplaceable(@TempDir Path tmp) throws IOException {
        // 按路径分别记录哈希。即便作者把另一个配置的默认内容粘贴到 water.conf，
        // 对 water.conf 而言这仍是一次编辑。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path waterConf = Files.createDirectories(gameDir.resolve("rtx-remix/mods/minecraft-logic/confs"))
                .resolve("water.conf");
        Files.writeString(waterConf, "previous release's cave");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                history(line(tmp, "previous release's cave", "rtx-remix/mods/minecraft-logic/confs/zones/cave.conf")),
                DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("previous release's cave", Files.readString(waterConf));
    }

    @Test
    void lineEndingsAloneDoNotMakeAConfAnEdit(@TempDir Path tmp) throws IOException {
        // 打包文件的换行符由构建者的 Git 配置决定，编辑器也可能转换换行。
        // 计算历史哈希时统一把 CRLF 转成 LF。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path confs = Files.createDirectories(gameDir.resolve("rtx-remix/mods/minecraft-logic/confs"));
        Files.writeString(confs.resolve("water.conf"), "previous\r\nwater\r\n");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                history(line(tmp, "previous\nwater\n", WATER_CONF)), DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped water", Files.readString(confs.resolve("water.conf")));
    }

    @Test
    void aConfMatchingTheCurrentDefaultIsNotRewritten(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Files.writeString(nativeRoot.resolve(WATER_CONF), "shipped\nwater\n");
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path waterConf = Files.createDirectories(gameDir.resolve("rtx-remix/mods/minecraft-logic/confs"))
                .resolve("water.conf");
        Files.writeString(waterConf, "shipped\r\nwater\r\n");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped\r\nwater\r\n", Files.readString(waterConf));
    }

    @Test
    void matchingMarkerWithMissingRuntimeDllReextractsTheSdk(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        Files.delete(gameDir.resolve("remix-sdk/d3d9.dll"));
        Files.writeString(gameDir.resolve("remix-sdk/runtime.dll"), "stale runtime");
        Files.writeString(gameDir.resolve("rtx.conf"), "stale defaults");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped runtime", Files.readString(gameDir.resolve("remix-sdk/d3d9.dll")));
        assertEquals("shipped companion", Files.readString(gameDir.resolve("remix-sdk/runtime.dll")));
        assertEquals("shipped defaults", Files.readString(gameDir.resolve("rtx.conf")));
        assertEquals("1.0|remix-sdk-win64", Files.readString(gameDir.resolve(".rtx-remix-version")));
    }

    @Test
    void matchingMarkerWithMissingSdkDirectoryReextractsTheSdk(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "1.0|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped runtime", Files.readString(gameDir.resolve("remix-sdk/d3d9.dll")));
        assertEquals("shipped companion", Files.readString(gameDir.resolve("remix-sdk/runtime.dll")));
    }

    @Test
    void matchingMarkerRestoresADeletedShippedConfWithoutReplacingTheSdk(@TempDir Path tmp)
            throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        Path waterConf = gameDir.resolve("rtx-remix/mods/minecraft-logic/confs/water.conf");
        Files.delete(waterConf);
        Files.writeString(gameDir.resolve("remix-sdk/d3d9.dll"), "existing runtime");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped water", Files.readString(waterConf));
        assertEquals("existing runtime", Files.readString(gameDir.resolve("remix-sdk/d3d9.dll")));
    }

    @Test
    void matchingMarkerNeverOverwritesAnEditedConf(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        Path waterConf = gameDir.resolve("rtx-remix/mods/minecraft-logic/confs/water.conf");
        Files.writeString(waterConf, "author's water");
        Files.writeString(gameDir.resolve("rtx.conf"), "edited defaults");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("author's water", Files.readString(waterConf));
        assertEquals("edited defaults", Files.readString(gameDir.resolve("rtx.conf")));

        Files.delete(gameDir.resolve("remix-sdk/d3d9.dll"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        assertEquals("author's water", Files.readString(waterConf),
                "repairing a missing runtime must preserve author-owned files too");
    }

    @Test
    void extractionWritesTheShippedTexturesBesideOtherFilesInTheTexturesFolder(@TempDir Path tmp)
            throws IOException {
        // 启动器直接把 JAR 放入 mods/ 时没有安装器复制运行时纹理，模组须自行将纹理写入加载位置。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path textures = Files.createDirectories(gameDir.resolve("textures"));
        Files.writeString(textures.resolve("unrelated.png"), "someone else's file");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped overcast", Files.readString(textures.resolve("overcast_thunderstorm_bc6u.dds")));
        assertEquals("someone else's file", Files.readString(textures.resolve("unrelated.png")));
        try (var listing = Files.list(textures)) {
            assertEquals(2, listing.count(), "no staging copies may be left behind");
        }
    }

    @Test
    void aVersionChangeReplacesAStaleTexture(@TempDir Path tmp) throws IOException {
        // 纹理由模组管理，配置由作者管理。发布替换纹理时，已有旧纹理的安装也必须得到更新。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path overcast = Files.createDirectories(gameDir.resolve("textures"))
                .resolve("overcast_thunderstorm_bc6u.dds");
        Files.writeString(overcast, "previous release's overcast");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped overcast", Files.readString(overcast));
    }

    @Test
    void matchingMarkerRestoresADeletedTextureWithoutReplacingTheSdk(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        Path overcast = gameDir.resolve("textures/overcast_thunderstorm_bc6u.dds");
        Files.delete(overcast);
        Files.writeString(gameDir.resolve("remix-sdk/d3d9.dll"), "existing runtime");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64", NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertEquals("shipped overcast", Files.readString(overcast));
        assertEquals("existing runtime", Files.readString(gameDir.resolve("remix-sdk/d3d9.dll")));
    }

    @Test
    void anInterruptedTextureWriteLeavesTheOldTextureAndNoStagingFile(@TempDir Path tmp) throws IOException {
        // 纹理目录与其他文件共用，若在纹理旁边留下未完成的暂存副本，后面没有其他清理步骤会删除它。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path textures = Files.createDirectories(gameDir.resolve("textures"));
        Files.writeString(textures.resolve("overcast_thunderstorm_bc6u.dds"), "previous release's overcast");
        AtomicInteger files = new AtomicInteger();
        AtomicLong bytes = new AtomicLong();

        IOException failure = assertThrows(IOException.class, () -> DirectoryRuntimePayload.extractTextures(
                nativeRoot, gameDir, false, DirectoryRuntimePayloadTest::openFailingPartway, millis -> { },
                DirectoryRuntimePayload.Reporter.NONE, files, bytes));

        assertEquals(READ_FAILURE, failure.getMessage());
        assertEquals("previous release's overcast",
                Files.readString(textures.resolve("overcast_thunderstorm_bc6u.dds")));
        assertEquals(List.of("overcast_thunderstorm_bc6u.dds"), fileNames(textures),
                "the staging file must not outlive the failure");
        assertEquals(0, files.get());
    }

    @Test
    void aTextureMoveBlockedByAnotherProgramSucceedsOnceItLetsGo(@TempDir Path tmp) throws IOException {
        // 准备好替换文件时，扫描程序可能仍占用正在使用的纹理。移动时沿用 SDK 重命名的等待策略。
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path overcast = Files.createDirectories(gameDir.resolve("textures"))
                .resolve("overcast_thunderstorm_bc6u.dds");
        Files.writeString(overcast, "previous release's overcast");
        List<Long> waits = new ArrayList<>();

        // java.io 打开文件时不共享删除权限，Windows 要等流关闭才允许替换。这里在第二次等待时关闭流。
        try (InputStream holder = new FileInputStream(overcast.toFile())) {
            DirectoryRuntimePayload.extractTextures(nativeRoot, gameDir, false, Files::newInputStream, millis -> {
                waits.add(millis);
                if (waits.size() == 2) {
                    closeUnchecked(holder);
                }
            }, DirectoryRuntimePayload.Reporter.NONE, new AtomicInteger(), new AtomicLong());
        }

        assertEquals(2, waits.size());
        assertEquals("shipped overcast", Files.readString(overcast));
        assertEquals(List.of("overcast_thunderstorm_bc6u.dds"), fileNames(overcast.getParent()));
    }

    @Test
    void aVersionChangeRemovesAnObsoleteRuntimeTextureOnly(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Path textures = Files.createDirectories(gameDir.resolve("textures"));
        Path obsolete = textures.resolve("water_normals_flipbook.dds");
        Path unrelated = textures.resolve("custom.dds");
        Files.writeString(obsolete, "previously shipped water normals");
        Files.writeString(unrelated, "author texture");
        Files.writeString(gameDir.resolve(".rtx-remix-version"), "0.9|remix-sdk-win64");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertFalse(Files.exists(obsolete));
        assertEquals("author texture", Files.readString(unrelated));
    }

    @Test
    void matchingMarkerStillRemovesAnObsoleteRuntimeTexture(@TempDir Path tmp) throws IOException {
        Path nativeRoot = createNativePayload(tmp);
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);
        Path obsolete = gameDir.resolve("textures/water_normals_flipbook.dds");
        Files.writeString(obsolete, "previously shipped water normals");

        DirectoryRuntimePayload.install(nativeRoot, gameDir, "1.0", "remix-sdk-win64",
                NO_HISTORY, DirectoryRuntimePayload.Reporter.NONE, INLINE_CLEANUP);

        assertFalse(Files.exists(obsolete));
    }

    @Test
    void aRenameBlockedByAnotherProgramSucceedsOnceItLetsGo() throws IOException {
        // 首次启动写入运行时并重命名暂存目录时，杀毒软件可能仍在扫描新写入的 DLL。
        AtomicInteger attempts = new AtomicInteger();
        List<Long> waits = new ArrayList<>();

        DirectoryRuntimePayload.retrying("Moving staging", () -> {
            if (attempts.incrementAndGet() <= 2) {
                throw new AccessDeniedException("remix-sdk.staging", "remix-sdk", null);
            }
        }, waits::add, new long[] {5, 10, 20});

        assertEquals(3, attempts.get());
        assertEquals(List.of(5L, 10L), waits);
    }

    @Test
    void aRenameThatStaysBlockedThrowsTheLastFailureAfterEveryDelay() {
        AtomicInteger attempts = new AtomicInteger();
        List<Long> waits = new ArrayList<>();

        AccessDeniedException thrown = assertThrows(AccessDeniedException.class, () ->
                DirectoryRuntimePayload.retrying("Moving staging", () -> {
                    throw new AccessDeniedException("attempt " + attempts.incrementAndGet());
                }, waits::add, new long[] {5, 10}));

        assertEquals(3, attempts.get());
        assertEquals(List.of(5L, 10L), waits);
        assertEquals("attempt 3", thrown.getFile());
    }

    @Test
    void aMissingSourceOrOccupiedDestinationIsNotRetried() {
        // 等待无法恢复消失的暂存目录，也不能清空已存在的目标。
        List<Long> waits = new ArrayList<>();

        assertThrows(NoSuchFileException.class, () -> DirectoryRuntimePayload.retrying("Moving staging", () -> {
            throw new NoSuchFileException("remix-sdk.staging");
        }, waits::add, new long[] {5}));
        assertThrows(FileAlreadyExistsException.class, () -> DirectoryRuntimePayload.retrying("Moving staging", () -> {
            throw new FileAlreadyExistsException("remix-sdk");
        }, waits::add, new long[] {5}));

        assertEquals(List.of(), waits);
    }

    @Test
    void anInterruptStopsTheRetriesAndKeepsTheInterruptFlag() {
        AtomicInteger attempts = new AtomicInteger();
        try {
            AccessDeniedException thrown = assertThrows(AccessDeniedException.class, () ->
                    DirectoryRuntimePayload.retrying("Moving staging", () -> {
                        attempts.incrementAndGet();
                        throw new AccessDeniedException("remix-sdk.staging");
                    }, millis -> {
                        throw new InterruptedException();
                    }, new long[] {5, 10}));

            assertEquals(1, attempts.get());
            assertEquals(1, thrown.getSuppressed().length);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void theRenameRetriesWaitAboutTenSecondsInAll() {
        // 等待时间既要允许扫描刚写入的运行时，也要避免首次启动看起来像卡住。
        long total = 0;
        for (long delay : DirectoryRuntimePayload.RENAME_RETRY_DELAYS_MS) {
            total += delay;
        }
        assertTrue(total >= 8_000 && total <= 12_000, "total retry wait was " + total + " ms");
    }

    private static Path createNativePayload(Path tmp) throws IOException {
        Path nativeRoot = Files.createDirectories(tmp.resolve("native"));
        Path sdk = Files.createDirectories(nativeRoot.resolve("remix-sdk-win64"));
        Files.writeString(sdk.resolve("d3d9.dll"), "shipped runtime");
        Files.writeString(sdk.resolve("runtime.dll"), "shipped companion");
        Files.writeString(nativeRoot.resolve("rtx.conf"), "shipped defaults");
        Path confs = Files.createDirectories(nativeRoot.resolve("rtx-remix/mods/minecraft-logic/confs"));
        Files.writeString(confs.resolve("water.conf"), "shipped water");
        Path textures = Files.createDirectories(nativeRoot.resolve("textures"));
        Files.writeString(textures.resolve("overcast_thunderstorm_bc6u.dds"), "shipped overcast");
        return nativeRoot;
    }

    private static ShippedPayloadHistory history(String... lines) {
        try {
            return ShippedPayloadHistory.parse(List.of(lines));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 以流方式打开 {@code file}，读完前一半字节后模拟读取失败。 */
    private static InputStream openFailingPartway(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException(READ_FAILURE);
            }
        };
        return new SequenceInputStream(new ByteArrayInputStream(content, 0, content.length / 2), failing);
    }

    private static List<String> fileNames(Path dir) throws IOException {
        try (var listing = Files.list(dir)) {
            return listing.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /** 生成历史记录行，表明 {@code content} 曾作为 {@code path} 的内容发布。 */
    private static String line(Path tmp, String content, String path) throws IOException {
        Path sample = Files.createTempFile(tmp, "shipped", ".conf");
        Files.writeString(sample, content);
        return ShippedPayloadHistory.contentHash(sample) + "  " + path;
    }

    @Test
    void restoreMissingRtxConfWritesTheShippedConfWhenTheLiveCopyWasDeleted(@TempDir Path tmp) throws IOException {
        // 版本标记匹配时跳过解压，若 rtx.conf 被删除，只有这条路径会恢复它。
        Path nativeRoot = Files.createDirectories(tmp.resolve("native"));
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Files.writeString(nativeRoot.resolve("rtx.conf"), "rtx.showUICursor = false");

        assertTrue(restoreMissingRtxConf(nativeRoot, gameDir));
        assertEquals("rtx.showUICursor = false", Files.readString(gameDir.resolve("rtx.conf")));
    }

    @Test
    void restoreMissingRtxConfLeavesAnExistingConfAlone(@TempDir Path tmp) throws IOException {
        // 版本不变时每次启动都会尝试恢复，因此不能覆盖用户在两次启动之间编辑的配置。
        Path nativeRoot = Files.createDirectories(tmp.resolve("native"));
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Files.writeString(nativeRoot.resolve("rtx.conf"), "shipped");
        Files.writeString(gameDir.resolve("rtx.conf"), "hand tuned");

        assertFalse(restoreMissingRtxConf(nativeRoot, gameDir));
        assertEquals("hand tuned", Files.readString(gameDir.resolve("rtx.conf")));
    }

    @Test
    void restoreMissingRtxConfIsANoOpWhenTheJarCarriesNoNativePayload(@TempDir Path tmp) throws IOException {
        // 开发环境直接加载类，没有随包的 native/ 根目录。
        Path gameDir = Files.createDirectories(tmp.resolve("game"));

        assertFalse(restoreMissingRtxConf(tmp.resolve("absent-native"), gameDir));
        assertFalse(Files.exists(gameDir.resolve("rtx.conf")));
    }

    @Test
    void anInterruptedRtxConfRestoreLeavesNoConfForLaterLaunchesToKeep(@TempDir Path tmp) throws IOException {
        // 只有 rtx.conf 缺失时才会恢复，若写入了截断的文件，要到下次版本变化时才会替换。
        Path nativeRoot = Files.createDirectories(tmp.resolve("native"));
        Path gameDir = Files.createDirectories(tmp.resolve("game"));
        Files.writeString(nativeRoot.resolve("rtx.conf"), "rtx.showUICursor = false");

        IOException failure = assertThrows(IOException.class, () -> DirectoryRuntimePayload.restoreMissingRtxConf(
                nativeRoot, gameDir, DirectoryRuntimePayloadTest::openFailingPartway, millis -> { },
                DirectoryRuntimePayload.Reporter.NONE));

        assertEquals(READ_FAILURE, failure.getMessage());
        assertEquals(List.of(), fileNames(gameDir));

        assertTrue(restoreMissingRtxConf(nativeRoot, gameDir));
        assertEquals("rtx.showUICursor = false", Files.readString(gameDir.resolve("rtx.conf")));
        assertEquals(List.of("rtx.conf"), fileNames(gameDir));
    }

    private static boolean restoreMissingRtxConf(Path nativeRoot, Path gameDir) throws IOException {
        return DirectoryRuntimePayload.restoreMissingRtxConf(
                nativeRoot, gameDir, Files::newInputStream, millis -> { }, DirectoryRuntimePayload.Reporter.NONE);
    }

    private static void closeUnchecked(InputStream stream) {
        try {
            stream.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
