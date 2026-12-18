/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 从模组中解包本地运行时、基础配置、纹理及配置层。模组管理 SDK 和基础配置，作者修改过的配置层文件必须保留。 */
public final class DirectoryRuntimePayload {
    private static final String VERSION_MARKER = ".rtx-remix-version";
    private static final String RTX_CONF = "rtx.conf";
    private static final String TEXTURES_DIR = "textures";
    private static final String[] OBSOLETE_RUNTIME_TEXTURES = {
            "water_normals_flipbook.dds"
    };
    private static final Executor RETIRED_SDK_CLEANUP = new Executor() {
        @Override
        public void execute(Runnable task) {
            Thread cleanup = new Thread(task, "DirectoryRuntimePayload-cleanup");
            cleanup.setDaemon(true);
            cleanup.start();
        }
    };

    private DirectoryRuntimePayload() {}

    public interface Reporter {
        Reporter NONE = new Reporter() {
            @Override public void info(String message) {}
            @Override public void warn(String message) {}
            @Override public void error(String message) {}
        };

        void info(String message);
        void warn(String message);
        void error(String message);
    }

    /** 把 Java 的 os.arch 属性转换为模组内对应的 SDK 目录名。 */
    public static String detectPlatformSdkDir(String osArch) {
        return "aarch64".equals(osArch) ? "remix-sdk-arm64" : "remix-sdk-win64";
    }

    /** 版本标记的格式为模组版本、竖线和架构目录，任一项变化都需要重新解包。 */
    static String buildMarker(String modVersion, String archDir) {
        return modVersion + "|" + archDir;
    }

    /** 逐字节比较版本标记，缺少标记视为不匹配。 */
    static boolean markerMatches(String a, String b) {
        return a != null && a.equals(b);
    }

    /** 检查压缩包内的原生资源目录是否包含所需架构。 */
    static boolean archSubdirPresent(Set<String> jarArchDirs, String detectedDir) {
        return jarArchDirs.contains(detectedDir);
    }

    /** 标记过期、缺失或运行时不完整时执行完整解包。标记一致时只补齐必要文件，保留作者自行修改的配置。 */
    public static void install(Path nativeRoot, Path gameDir, String modVersion, String archDir,
                               ShippedPayloadHistory history, Reporter reporter)
            throws IOException {
        install(nativeRoot, gameDir, modVersion, archDir, history, reporter, RETIRED_SDK_CLEANUP);
    }

    static void install(
            Path nativeRoot,
            Path gameDir,
            String modVersion,
            String archDir,
            ShippedPayloadHistory history,
            Reporter reporter,
            Executor retiredSdkCleanup)
            throws IOException {
        String expectedMarker = buildMarker(modVersion, archDir);
        Path versionFile = gameDir.resolve(VERSION_MARKER);
        Path remixSdkDir = gameDir.resolve("remix-sdk");

        // 即使不需要重新解包，也要尝试回收之前退役的 SDK。
        cleanupRetiredSdkDirs(gameDir);
        if (!Files.isDirectory(nativeRoot)) {
            reporter.warn("No native/ directory in mod archive, skipping extraction");
            return;
        }

        AtomicInteger fileCount = new AtomicInteger();
        AtomicLong totalBytes = new AtomicLong();
        AtomicInteger keptCount = new AtomicInteger();
        if (Files.exists(versionFile)) {
            String existing = new String(Files.readAllBytes(versionFile), StandardCharsets.UTF_8).trim();
            if (markerMatches(existing, expectedMarker)) {
                if (Files.isRegularFile(remixSdkDir.resolve("d3d9.dll"))) {
                    cleanupObsoleteRuntimeTextures(gameDir, reporter);
                    if (restoreMissingRtxConf(nativeRoot, gameDir, Files::newInputStream, Thread::sleep, reporter)) {
                        reporter.info("Restored mod-owned " + RTX_CONF
                                + " after it was deleted since the last extraction");
                    }
                    extractTextures(nativeRoot, gameDir, true, Files::newInputStream, Thread::sleep, reporter,
                            fileCount, totalBytes);
                    extractAuthorPayload(nativeRoot, gameDir, history, reporter,
                            fileCount, totalBytes, keptCount);
                    reporter.info("Native runtime " + expectedMarker + " already extracted; restored or updated "
                            + fileCount.get() + " payload file(s)");
                    return;
                }
                reporter.info("Native runtime " + expectedMarker + " is missing, re-extracting natives");
            } else {
                reporter.info("Marker changed (" + existing + " -> " + expectedMarker
                        + "), re-extracting natives");
            }
        }

        // 单架构包必须在改动现有安装之前确认架构匹配。
        Set<String> jarArchDirs;
        try (Stream<Path> scanStream = Files.list(nativeRoot)) {
            jarArchDirs = scanStream
                    .filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.startsWith("remix-sdk-"))
                    .collect(Collectors.toSet());
        }

        if (!archSubdirPresent(jarArchDirs, archDir)) {
            reporter.error(
                    "This archive contains SDK binaries for " + jarArchDirs + " but the current "
                    + "machine requires " + archDir + ". This is a single-platform archive "
                    + "built for a different architecture. Install the matching "
                    + archDir + " archive instead.");
            return;  // 失败时不写版本标记，后续初始化会明确报告错误。
        }

        cleanupObsoleteRuntimeTextures(gameDir, reporter);

        Path sdkStaging = gameDir.resolve("remix-sdk.staging");
        Path rtxConfFile = gameDir.resolve(RTX_CONF);
        Path rtxConfStaging = gameDir.resolve(RTX_CONF + ".staging");

        // 先清理上次运行中断留下的暂存目录。
        if (Files.exists(sdkStaging)) deleteRecursively(sdkStaging);
        Files.deleteIfExists(rtxConfStaging);

        // 模组管理的文件先完整暂存，准备就绪后才替换实际文件。
        try (Stream<Path> topStream = Files.list(nativeRoot)) {
            for (Path entry : (Iterable<Path>) topStream::iterator) {
                String name = entry.getFileName().toString();
                if (Files.isDirectory(entry)) {
                    if (name.equals(archDir)) {
                        extractTree(entry, sdkStaging, fileCount, totalBytes);
                    }
                } else if (RTX_CONF.equals(name)) {
                    Files.copy(entry, rtxConfStaging, StandardCopyOption.REPLACE_EXISTING);
                    fileCount.incrementAndGet();
                    totalBytes.addAndGet(Files.size(entry));
                } else {
                    Path target = gameDir.resolve(name);
                    Files.createDirectories(target.getParent() != null ? target.getParent() : gameDir);
                    Files.copy(entry, target, StandardCopyOption.REPLACE_EXISTING);
                    fileCount.incrementAndGet();
                    totalBytes.addAndGet(Files.size(entry));
                }
            }
        }
        extractTextures(nativeRoot, gameDir, false, Files::newInputStream, Thread::sleep, reporter,
                fileCount, totalBytes);
        extractAuthorPayload(nativeRoot, gameDir, history, reporter, fileCount, totalBytes, keptCount);

        // 提交阶段若任一次移动失败，不写入版本标记，下次启动将重试完整解包。
        retireAndSwap(remixSdkDir, sdkStaging, retiredSdkCleanup, reporter);

        if (Files.exists(rtxConfStaging)) {
            // 一次重命名完成替换，确保实际配置文件不会在两次操作之间消失。
            retrying("Moving " + rtxConfStaging + " to " + rtxConfFile,
                    () -> moveReplacing(rtxConfStaging, rtxConfFile),
                    Thread::sleep, RENAME_RETRY_DELAYS_MS, reporter);
        }

        Files.write(versionFile, expectedMarker.getBytes(StandardCharsets.UTF_8));
        reporter.info("Extracted " + fileCount.get() + " files ("
                + totalBytes.get() / (1024 * 1024) + " MB) for " + expectedMarker + " to "
                + gameDir.toAbsolutePath()
                + (keptCount.get() > 0
                        ? " (kept " + keptCount.get() + " edited file(s); delete one to restore its shipped default)"
                        : ""));
    }

    private static void extractAuthorPayload(
            Path nativeRoot,
            Path gameDir,
            ShippedPayloadHistory history,
            Reporter reporter,
            AtomicInteger fileCount,
            AtomicLong totalBytes,
            AtomicInteger keptCount) throws IOException {
        try (Stream<Path> topStream = Files.list(nativeRoot)) {
            for (Path entry : (Iterable<Path>) topStream::iterator) {
                String name = entry.getFileName().toString();
                if (Files.isDirectory(entry) && !name.startsWith("remix-sdk-") && !TEXTURES_DIR.equals(name)) {
                    extractAuthorTree(entry, gameDir.resolve(name), name, history, reporter,
                            Files::newInputStream, fileCount, totalBytes, keptCount);
                }
            }
        }
    }

    /** 写入发行包包含的运行时纹理，不删除玩家自行添加的其他文件。 */
    static void extractTextures(Path nativeRoot, Path gameDir, boolean onlyMissing,
                                FileOpener opener, Sleeper sleeper, Reporter reporter,
                                AtomicInteger fileCount, AtomicLong totalBytes) throws IOException {
        Path bundled = nativeRoot.resolve(TEXTURES_DIR);
        if (!Files.isDirectory(bundled)) {
            return;
        }
        Path texturesDir = gameDir.resolve(TEXTURES_DIR);
        try (Stream<Path> stream = Files.list(bundled)) {
            for (Path texture : (Iterable<Path>) stream::iterator) {
                String name = texture.getFileName().toString();
                Path live = texturesDir.resolve(name);
                if (!Files.isRegularFile(texture) || (onlyMissing && Files.exists(live))) {
                    continue;
                }
                // 先写入同目录的暂存文件，避免中断时留下内容不完整的目标文件。
                Files.createDirectories(texturesDir);
                writeThroughStaging(texture, live, opener, sleeper, reporter);
                fileCount.incrementAndGet();
                totalBytes.addAndGet(Files.size(live));
            }
        }
    }

    /** 移除旧版曾管理且当前不再分发的文件，未能移除的条目留到下次启动重试。 */
    private static void cleanupObsoleteRuntimeTextures(Path gameDir, Reporter reporter) {
        Path texturesDir = gameDir.resolve(TEXTURES_DIR);
        for (String name : OBSOLETE_RUNTIME_TEXTURES) {
            Path obsolete = texturesDir.resolve(name);
            try {
                if (Files.deleteIfExists(obsolete)) {
                    reporter.info("Removed obsolete mod-owned runtime texture " + obsolete);
                }
            } catch (IOException e) {
                reporter.warn("Could not remove obsolete runtime texture " + obsolete
                        + " (" + e + "); will retry next launch");
            }
        }
    }

    /** 在需要恢复默认配置时把包内的 rtx.conf 复制到游戏目录。 */
    static boolean restoreMissingRtxConf(
            Path nativeRoot, Path gameDir, FileOpener opener, Sleeper sleeper, Reporter reporter) throws IOException {
        Path liveConf = gameDir.resolve(RTX_CONF);
        if (Files.exists(liveConf)) {
            return false;
        }
        Path bundledConf = nativeRoot.resolve(RTX_CONF);
        if (!Files.isRegularFile(bundledConf)) {
            return false;
        }
        writeThroughStaging(bundledConf, liveConf, opener, sleeper, reporter);
        return true;
    }

    static void extractTree(Path src, Path dst, AtomicInteger fileCount, AtomicLong totalBytes) throws IOException {
        Files.createDirectories(dst);
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                createTargetDirectory(src, dst, dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                copyFile(file, dst.resolve(src.relativize(file).toString()), attrs, fileCount, totalBytes);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void extractAuthorTree(
            Path src,
            Path dst,
            String historyRoot,
            ShippedPayloadHistory history,
            Reporter reporter,
            FileOpener opener,
            AtomicInteger fileCount,
            AtomicLong totalBytes,
            AtomicInteger keptCount) throws IOException {
        Files.createDirectories(dst);
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                createTargetDirectory(src, dst, dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String rel = src.relativize(file).toString().replace('\\', '/');
                Path target = dst.resolve(rel);
                if (Files.exists(target)) {
                    String liveHash = ShippedPayloadHistory.contentHash(target);
                    if (liveHash.equals(ShippedPayloadHistory.contentHash(file))) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (!history.shipped(historyRoot + "/" + rel, liveHash)) {
                        keptCount.incrementAndGet();
                        return FileVisitResult.CONTINUE;
                    }
                    reporter.info("Updating unedited " + target + " to its current shipped default");
                }
                writeThroughStaging(file, target, opener, Thread::sleep, reporter);
                fileCount.incrementAndGet();
                totalBytes.addAndGet(attrs.size());
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** 打开包内待复制文件的输入流，测试可以替换为能模拟读取故障的流。 */
    @FunctionalInterface
    interface FileOpener {
        InputStream open(Path file) throws IOException;
    }

    /** 在目标旁完成暂存和刷盘后再替换，避免半写入的文件被误判为作者修改。 */
    static void writeThroughStaging(
            Path file, Path target, FileOpener opener, Sleeper sleeper, Reporter reporter) throws IOException {
        Path staging = target.resolveSibling(target.getFileName() + ".staging");
        try {
            try (InputStream in = opener.open(file);
                 FileChannel out = FileChannel.open(staging, StandardOpenOption.CREATE,
                         StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                OutputStream bytes = Channels.newOutputStream(out);
                byte[] chunk = new byte[8192];
                for (int read = in.read(chunk); read != -1; read = in.read(chunk)) {
                    bytes.write(chunk, 0, read);
                }
                out.force(true);
            }
            retrying("Moving " + staging + " to " + target, () -> moveReplacing(staging, target),
                    sleeper, RENAME_RETRY_DELAYS_MS, reporter);
        } catch (IOException e) {
            try {
                // 仅处理已知的单个文件，同名目录不归模组管理。
                Files.deleteIfExists(staging);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    /** 优先用单次原子移动替换目标，文件系统不支持时按可用方式回退。 */
    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void createTargetDirectory(Path src, Path dst, Path dir) throws IOException {
        Path rel = src.relativize(dir);
        if (!rel.toString().isEmpty()) {
            Files.createDirectories(dst.resolve(rel.toString()));
        }
    }

    /** 直接写入目标，失败时会留下不完整文件，因此只用于未发布的暂存目录。 */
    private static void copyFile(
            Path file,
            Path target,
            BasicFileAttributes attrs,
            AtomicInteger fileCount,
            AtomicLong totalBytes) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = Files.newInputStream(file)) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        fileCount.incrementAndGet();
        totalBytes.addAndGet(attrs.size());
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** 将现用 SDK 原子重命名为退役目录，再将暂存目录移入正式位置。被其他进程锁定的旧文件可以延迟回收。 */
    private static void retireAndSwap(
            Path remixSdkDir, Path sdkStaging, Executor cleanup, Reporter reporter) throws IOException {
        if (Files.exists(remixSdkDir)) {
            Path retired = remixSdkDir.resolveSibling(
                    remixSdkDir.getFileName() + ".old-" + System.nanoTime());
            retrying("Retiring " + remixSdkDir, () -> Files.move(remixSdkDir, retired),
                    Thread::sleep, RENAME_RETRY_DELAYS_MS, reporter);
            cleanup.execute(() -> deleteQuietly(retired));
        }
        retrying("Moving " + sdkStaging + " to " + remixSdkDir,
                () -> Files.move(sdkStaging, remixSdkDir),
                Thread::sleep, RENAME_RETRY_DELAYS_MS, reporter);
    }

    static final long[] RENAME_RETRY_DELAYS_MS =
            {50, 100, 200, 400, 800, 1000, 1500, 2000, 2000, 2000};

    @FunctionalInterface
    interface FileOperation {
        void run() throws IOException;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    static void retrying(
            String description,
            FileOperation operation,
            Sleeper sleeper,
            long[] delaysMs) throws IOException {
        retrying(description, operation, sleeper, delaysMs, Reporter.NONE);
    }

    static void retrying(
            String description,
            FileOperation operation,
            Sleeper sleeper,
            long[] delaysMs,
            Reporter reporter) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                operation.run();
                if (attempt > 0) {
                    reporter.info(description + " succeeded after " + attempt
                            + (attempt == 1 ? " retry" : " retries"));
                }
                return;
            } catch (NoSuchFileException | FileAlreadyExistsException e) {
                throw e;
            } catch (IOException e) {
                if (attempt >= delaysMs.length) {
                    throw e;
                }
                if (attempt == 0) {
                    reporter.warn(description + " failed (" + e + "); retrying for up to "
                            + ((totalMillis(delaysMs) + 999) / 1000)
                            + " s, since another program, usually an antivirus scan, "
                            + "may still have the new files open");
                }
                try {
                    sleeper.sleep(delaysMs[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    e.addSuppressed(interrupted);
                    throw e;
                }
            }
        }
    }

    private static long totalMillis(long[] delaysMs) {
        long total = 0;
        for (long delay : delaysMs) {
            total += delay;
        }
        return total;
    }

    /** 尽量清理先前因文件锁等原因留下的旧版 SDK 目录。 */
    private static void cleanupRetiredSdkDirs(Path gameDir) {
        try (Stream<Path> stream = Files.list(gameDir)) {
            stream
                    .filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("remix-sdk.old-"))
                    .forEach(DirectoryRuntimePayload::deleteQuietly);
        } catch (IOException ignored) {
            // 列举游戏目录失败时跳过本轮回收。
        }
    }

    private static void deleteQuietly(Path root) {
        try {
            deleteRecursively(root);
        } catch (Exception ignored) {
            // 文件锁定或文件系统暂时不可用，留到下次启动重试。
        }
    }
}
