/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.benchmark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.RemixRenderer;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.camera.CameraController;
import com.nvidia.rtxremix.minecraft.camera.StillShot;
import jdk.jfr.Event;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.RecordingState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 通过 {@code /rtx benchmark} 或 {@code auto_benchmark.json} 启动基准测试并采集性能数据。
 * 相机路径由 {@link CameraController} 录制。测试直接按帧号以虚拟 60 Hz 采样，
 * 第 n 帧取 {@code round(n * 1000 / 60)} 毫秒，不超过路径终点。自动帧数为
 * {@code max(2, ceil(durationMs * 60 / 1000) + 1)}，确保即使路径很短也能到达准确的终点。
 * 测试采样绕过交互回放的卡顿平滑、目标延迟和时钟重新定位，保持交互时钟和诊断数据不变。
 * 帧号使用整数，超过 {@link #MAX_BENCHMARK_CAMERA_DURATION_MS} 的路径仅能交互回放。
 */
public class BenchmarkController {

    private static final Logger LOGGER = LoggerFactory.getLogger(BenchmarkController.class);

    private enum State { IDLE, WAITING_FOR_WORLD, WARMUP, RECORDING, STILLS, COMPLETE }

    private static final String DEFAULT_CAMERA_PATH_NAME = "simple";
    private static final String TRIGGER_MODE_BENCHMARK = "benchmark";
    private static final String TRIGGER_MODE_PLAY = "play";
    private static final String TRIGGER_MODE_STILLS = "stills";
    private static final String DEFAULT_SHOT_SET = "docs";
    private static final int BENCHMARK_CAMERA_HZ = 60;
    static final long MAX_BENCHMARK_CAMERA_DURATION_MS =
            CameraController.fixed60TimeMs(Integer.MAX_VALUE - 1L);
    private static final int QUICKPLAY_FALLBACK_TICKS = 20 * 45;
    private static final String STATUS_FILE_NAME = "benchmark_status.json";
    private static final long STATUS_HEARTBEAT_INTERVAL_MS = 1_000L;
    /** 固定静态镜头天气的时长，确保画面稳定前天气不变。 */
    private static final int WEATHER_HOLD_TICKS = 24_000;

    private State state = State.IDLE;
    private boolean worldJoinRequested = false;
    private boolean autoTriggerPending = false;
    private boolean quickPlayWorldLoad = false;
    private int quickPlayWaitTicks = 0;
    private boolean jfrFlushed = false;
    private boolean disableWorldSaving = false;
    private boolean worldSavingDisabled = false;
    private final CameraController cameraController;
    private final IdentityHashMap<ServerLevel, Boolean> previousWorldSavingDisabled = new IdentityHashMap<>();
    // 世界加载期间暂停预热计数。仅在暂停和恢复的瞬间记录日志。
    private boolean warmupHeldForLoadScreen = false;
    // 运行配置
    private int warmupFrames = 1200;
    /** 预热巡回结束后在路径起点保持的帧数，确保静止起步。 */
    static final int WARMUP_SETTLE_FRAMES = 120;
    /**
     * 预热巡回速度相对于录制速度的上限。过快会使地形加载和实体采集异常集中，
     * 因此路径太长时延长预热时间。
     */
    static final double WARMUP_LAP_MAX_SPEED = 2.0;
    private boolean warmupLap = false;
    private int recordFrames = 900;
    private boolean exitOnComplete = false;
    private String exitMode = "halt";
    private int postResultExitDelaySeconds = 0;
    private String benchmarkWorldName = "";
    private String benchmarkSaveName = "";
    private String benchmarkWorldVersion = "";
    private String cameraStorageKey = "";
    private Path cameraCanonicalDirectory = null;
    private Path shotSetDirectory = null;
    private String cameraPathName = DEFAULT_CAMERA_PATH_NAME;
    private String autoTriggerMode = TRIGGER_MODE_BENCHMARK;
    private String shotSetName = DEFAULT_SHOT_SET;
    private final List<String> shotFilter = new ArrayList<>();
    private StillShotSession.Settle shotSettle = StillShotSession.Settle.DEFAULT;
    private StillShotSession stillShots;
    private int stillShotColumns = -1;
    private boolean captureStillShotAtFrameEnd = false;
    private boolean hudHiddenBeforeStills = false;
    private final AtomicInteger pendingStillShotWrites = new AtomicInteger();
    private final AtomicBoolean stillShotWriteFailed = new AtomicBoolean();
    private int screenshotFrameCount = 5;
    private int screenshotInterval = 0; // 兼容旧版每隔 N 个记录帧截图的设置，0 表示禁用。
    private final SortedSet<Integer> explicitScreenshotFrames = new TreeSet<>();
    private final SortedSet<Integer> scheduledScreenshotFrames = new TreeSet<>();
    private final Set<Integer> capturedScreenshotFrames = new HashSet<>();

    // 以固定 60 Hz 采样时的路径总帧数。
    private int totalPathFrames = 0;
    private String cameraPreparationError = "";

    // 帧进度
    private int currentFrame = 0;

    // 逐帧记录的数据
    private long[] frameTimeNanos;
    private long[][] sectionTimeNanos;
    private long[][] counterValues;
    private int sectionCount;
    private int counterCount;
    private int pendingFrameTimeIndex = -1;
    private boolean finishAfterPendingFrameTime = false;
    private long lastStatusHeartbeatMillis = 0L;
    private long statusSequence = 0L;

    // 构建时写入 benchmark.properties 的 Git 信息。
    private String gitCommit = "unknown";
    private String gitBranch = "unknown";

    public BenchmarkController() {
        this(new CameraController());
    }

    public BenchmarkController(CameraController cameraController) {
        this.cameraController = Objects.requireNonNull(cameraController, "cameraController");
        loadGitInfo();
    }

    private void loadGitInfo() {
        try (InputStream is = getClass().getResourceAsStream("/benchmark.properties")) {
            if (is != null) {
                Properties props = new Properties();
                props.load(is);
                gitCommit = props.getProperty("git.commit", "unknown");
                gitBranch = props.getProperty("git.branch", "unknown");
            }
        } catch (IOException e) {
            LOGGER.warn("Could not load benchmark.properties", e);
        }
    }

    /** 每个客户端刻检查一次触发器，即使仍在主菜单也会执行。读取触发器后立即删除，等待世界加载。 */
    public void onClientTick(Minecraft client) {
        if (state != State.IDLE) return;
        if (autoTriggerPending) {
            maybeFallbackFromQuickPlay(client);
            return;
        }
        if (worldJoinRequested) return;

        Path triggerFile = client.gameDirectory.toPath().resolve("benchmark").resolve("auto_benchmark.json");
        if (!Files.exists(triggerFile)) return;

        // 读取后立即删除，防止同一次运行被重复触发。
        try {
            String json = Files.readString(triggerFile);
            Files.delete(triggerFile);

            applyTrigger(JsonParser.parseString(json).getAsJsonObject());
            // 存档不存在时保持交互相机状态，不中断玩家正在进行的录制。
            if (!benchmarkSaveExists(client.gameDirectory.toPath())) {
                resetAutoTriggerFields();
                return;
            }
            configureCameraTarget();
            cameraController.stop();
            autoTriggerPending = true;
            quickPlayWaitTicks = 0;
        } catch (Exception e) {
            LOGGER.error("Failed to read auto_benchmark.json", e);
            resetAutoTriggerFields();
            return;
        }

        if (client.level != null) {
            LOGGER.info("Auto-benchmark trigger detected in loaded world, waiting for player...");
            return;
        }

        if (quickPlayWorldLoad) {
            LOGGER.info("Benchmark trigger mode '{}' detected, waiting for vanilla QuickPlay to load world '{}'...",
                    autoTriggerMode, benchmarkSaveName);
            return;
        }

        requestBenchmarkWorldLoad(client, "auto-trigger");
    }

    /**
     * 从触发器读取本次基准测试。benchmarkWorld 是报告中的场景名，默认也用作存档目录名。
     * 启动器暂存了世界副本时，由 benchmarkSave 明确指定要打开的目录。
     *
     * @param config 从磁盘读取的触发器
     * @throws IllegalArgumentException 未指定世界、存档名不安全或截图计划无效
     */
    void applyTrigger(JsonObject config) {
        benchmarkWorldName = requiredTriggerString(config, "benchmarkWorld");
        benchmarkSaveName = CameraController.requireManagedComponent(
                config.has("benchmarkSave") ? requiredTriggerString(config, "benchmarkSave") : benchmarkWorldName,
                "基准测试存档名");
        autoTriggerMode = config.has("mode")
                ? sanitizeAutoTriggerMode(config.get("mode").getAsString())
                : TRIGGER_MODE_BENCHMARK;
        warmupFrames = config.has("warmupFrames") ? config.get("warmupFrames").getAsInt() : 1200;
        warmupLap = config.has("warmupLap") && config.get("warmupLap").getAsBoolean();
        exitOnComplete = config.has("exitOnComplete") && config.get("exitOnComplete").getAsBoolean();
        postResultExitDelaySeconds = config.has("postResultExitDelaySeconds")
                ? Math.max(0, config.get("postResultExitDelaySeconds").getAsInt())
                : 0;
        exitMode = config.has("exitMode") ? sanitizeExitMode(config.get("exitMode").getAsString()) : "halt";
        benchmarkWorldVersion = config.has("worldVersion")
                ? config.get("worldVersion").getAsString()
                : "";
        cameraStorageKey = config.has("cameraStorageKey")
                ? config.get("cameraStorageKey").getAsString()
                : "";
        String canonicalDirectory = optionalTriggerString(config, "cameraCanonicalDirectory");
        cameraCanonicalDirectory = canonicalDirectory.isEmpty() ? null : Path.of(canonicalDirectory);
        String shotDirectory = optionalTriggerString(config, "shotSetDirectory");
        shotSetDirectory = shotDirectory.isEmpty() ? null : Path.of(shotDirectory);
        cameraPathName = config.has("cameraPath")
                ? config.get("cameraPath").getAsString()
                : DEFAULT_CAMERA_PATH_NAME;
        shotSetName = config.has("shotSet") ? requiredTriggerString(config, "shotSet") : DEFAULT_SHOT_SET;
        shotFilter.clear();
        if (config.has("shots") && config.get("shots").isJsonArray()) {
            for (JsonElement element : config.getAsJsonArray("shots")) {
                shotFilter.add(element.getAsString());
            }
        }
        shotSettle = new StillShotSession.Settle(
                getNonNegativeInt(config, "settleFrames", StillShotSession.Settle.DEFAULT.minFrames()),
                getNonNegativeInt(config, "quietFrames", StillShotSession.Settle.DEFAULT.quietFrames()),
                Math.max(1, getNonNegativeInt(config, "maxSettleFrames", StillShotSession.Settle.DEFAULT.maxFrames())));
        configureScreenshots(config);
        quickPlayWorldLoad = config.has("quickPlayWorldLoad") && config.get("quickPlayWorldLoad").getAsBoolean();
        disableWorldSaving = config.has("disableWorldSaving") && config.get("disableWorldSaving").getAsBoolean();
        if (config.has("recordFrames")) {
            recordFrames = config.get("recordFrames").getAsInt();
        } else {
            recordFrames = -1; // 根据路径时长自动计算帧数。
        }
    }

    private static String requiredTriggerString(JsonObject config, String key) {
        String value = optionalTriggerString(config, key);
        if (value.isEmpty()) {
            throw new IllegalArgumentException("auto_benchmark.json needs " + key);
        }
        return value;
    }

    private static String optionalTriggerString(JsonObject config, String key) {
        if (!config.has(key) || config.get(key).isJsonNull()) {
            return "";
        }
        return config.get(key).getAsString().trim();
    }

    boolean benchmarkSaveExists(Path gameDirectory) {
        Path world = gameDirectory.resolve("saves").resolve(benchmarkSaveName);
        if (Files.isDirectory(world, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        LOGGER.warn("Auto-benchmark save '{}' is missing or is a link at {}", benchmarkSaveName, world);
        return false;
    }

    private void requestBenchmarkWorldLoad(Minecraft client, String reason) {
        requestBenchmarkWorldLoad(reason, name -> MinecraftWorldOpen.open(client, name, () -> {
            LOGGER.warn("已取消载入世界");
            clearPendingAutoBenchmark();
        }));
    }

    void requestBenchmarkWorldLoad(String reason, Consumer<String> openWorld) {
        if (worldJoinRequested) return;

        LOGGER.info("Auto-benchmark trigger detected, loading world '{}' via {}...", benchmarkSaveName, reason);
        worldJoinRequested = true;
        quickPlayWorldLoad = false;
        quickPlayWaitTicks = 0;

        try {
            openWorld.accept(benchmarkSaveName);
        } catch (Exception e) {
            LOGGER.error("Failed to auto-load benchmark world", e);
            clearPendingAutoBenchmark();
        }
    }

    private void clearPendingAutoBenchmark() {
        resetAutoTriggerFields();
        cameraController.clearManagedTarget();
    }

    private void resetAutoTriggerFields() {
        worldJoinRequested = false;
        autoTriggerPending = false;
        quickPlayWorldLoad = false;
        quickPlayWaitTicks = 0;
        disableWorldSaving = false;
        benchmarkWorldName = "";
        benchmarkSaveName = "";
        benchmarkWorldVersion = "";
        cameraStorageKey = "";
        cameraCanonicalDirectory = null;
        shotSetDirectory = null;
        cameraPathName = DEFAULT_CAMERA_PATH_NAME;
        shotSetName = DEFAULT_SHOT_SET;
        shotFilter.clear();
        shotSettle = StillShotSession.Settle.DEFAULT;
        endStillShots(null);
        autoTriggerMode = TRIGGER_MODE_BENCHMARK;
        pendingFrameTimeIndex = -1;
        finishAfterPendingFrameTime = false;
        resetScreenshotConfig();
    }

    private String describeCurrentScreen(Minecraft client) {
        return client.screen == null ? "none" : client.screen.getClass().getName();
    }

    static boolean isWorldLoadScreenName(String screenSimpleName) {
        return screenSimpleName.contains("LevelLoading") || screenSimpleName.contains("DownloadingTerrain");
    }

    private boolean isWorldLoadScreen(Minecraft client) {
        if (client.screen == null) return false;
        return isWorldLoadScreenName(client.screen.getClass().getSimpleName());
    }

    private void maybeFallbackFromQuickPlay(Minecraft client) {
        if (!quickPlayWorldLoad || worldJoinRequested || client.level != null) return;
        quickPlayWaitTicks++;
        if (quickPlayWaitTicks < QUICKPLAY_FALLBACK_TICKS || isWorldLoadScreen(client)) return;

        LOGGER.warn("QuickPlay did not load benchmark world '{}' after {} ticks; current screen is {}; falling back to direct world load.",
                benchmarkSaveName, quickPlayWaitTicks, describeCurrentScreen(client));
        requestBenchmarkWorldLoad(client, "QuickPlay fallback");
    }

    /** 每帧更新相机前检查触发器。基准测试期间由此处控制相机位置。 */
    public void onFrameStart(PerformanceTimer perfTimer) {
        // 世界加载后才应用客户端刻已解析的触发器。
        if (state == State.IDLE && autoTriggerPending) {
            Minecraft client = Minecraft.getInstance();
            if (client.player != null && client.level != null) {
                // QuickPlay 可能已进入另一个世界。此时不能移动玩家或禁用该世界的保存。
                MinecraftServer server = client.getSingleplayerServer();
                Path expected = client.gameDirectory.toPath().resolve("saves")
                        .resolve(benchmarkSaveName).toAbsolutePath().normalize();
                if (server == null || !expected.equals(
                        server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize())) {
                    LOGGER.warn("Benchmark cancelled because '{}' is not the loaded world", benchmarkSaveName);
                    notifyPlayer(client, "当前世界与目标存档“" + benchmarkSaveName + "”不符，已取消基准测试。");
                    clearPendingAutoBenchmark();
                    return;
                }
                autoTriggerPending = false;
                worldJoinRequested = false;
                quickPlayWorldLoad = false;
                quickPlayWaitTicks = 0;

                if (TRIGGER_MODE_PLAY.equals(autoTriggerMode)) {
                    notifyPlayer(client, "已加载基准测试世界：" + benchmarkSaveName
                            + "。可使用 /rtx camera 的 record、play、seek 子命令。");
                    LOGGER.info("Benchmark world '{}' loaded for play mode", benchmarkSaveName);
                    autoTriggerMode = TRIGGER_MODE_BENCHMARK;
                    return;
                }

                if (TRIGGER_MODE_STILLS.equals(autoTriggerMode)) {
                    startStillShots(client);
                    return;
                }

                if (!prepareCameraPath()) {
                    notifyPlayer(client, "无法开始基准测试：" + cameraPreparationError);
                    LOGGER.error("Cannot start benchmark: {}", cameraPreparationError);
                    clearPendingAutoBenchmark();
                    return;
                }
                if (recordFrames < 0) {
                    recordFrames = Math.max(totalPathFrames, 60);
                }
                if (warmupLap && totalPathFrames > 0) {
                    int lapNeeded = warmupLapFrames(totalPathFrames);
                    if (warmupFrames < lapNeeded) {
                        LOGGER.info("warmupLap: extending warmup {} -> {} frames to cover the path at <= {}x",
                                warmupFrames, lapNeeded, WARMUP_LAP_MAX_SPEED);
                        warmupFrames = lapNeeded;
                    }
                }
                LOGGER.info("Auto-trigger starting: warmup={}, record={}, exit={}, world={}, path={}",
                        warmupFrames, recordFrames, exitOnComplete, benchmarkWorldName, cameraPathName);
                disableWorldSavingForBenchmark(client);
                resetBenchmarkStatus();
                state = State.WARMUP;
                currentFrame = 0;
                warmupHeldForLoadScreen = false;
                perfTimer.setBenchmarkMode(true);
                writeBenchmarkStatus("warmup-start", true);
                // 切换状态的这一帧就计入预热，应在 Minecraft 构建渲染相机前应用起始姿态。
                cameraController.holdBenchmarkStart();
            }
            return;
        }

        if (state == State.STILLS) {
            Minecraft client = Minecraft.getInstance();
            StillShot shot = stillShots.current();
            if (shot == null || client.player == null || client.level == null) {
                return;
            }
            if (stillShots.needsApply()) {
                applyStillShotScene(client, shot);
                stillShots.markApplied();
                writeBenchmarkStatus("stills:" + shot.name(), true);
            }
            cameraController.holdStillShot(client, shot);
            return;
        }

        if (state == State.IDLE) return;

        if (state == State.WAITING_FOR_WORLD) {
            Minecraft client = Minecraft.getInstance();
            if (client.player != null && client.level != null) {
                LOGGER.info("World loaded, starting warmup ({} frames)", warmupFrames);
                resetBenchmarkStatus();
                state = State.WARMUP;
                currentFrame = 0;
                warmupHeldForLoadScreen = false;
                perfTimer.setBenchmarkMode(true);
                writeBenchmarkStatus("warmup-start", true);
                cameraController.holdBenchmarkStart();
            }
            return;
        }

        // 默认在起点预热，使首访开销落在记录时段。开启 warmupLap 后先沿路径走一遍，
        // 再停在起点，使管线编译、首次 BLAS 构建和纹理上传发生在记录前。
        if (state == State.WARMUP) {
            int pathFrame = warmupLap && totalPathFrames > 0
                    ? warmupLapPathFrame(currentFrame, warmupFrames, totalPathFrames)
                    : 0;
            cameraController.applyBenchmarkTime(benchmarkCameraTimeMs(pathFrame));
        }

        // 路径以时间为轴，只有基准测试时钟按 60 Hz 逐帧推进。
        if (state == State.RECORDING) {
            cameraController.applyBenchmarkTime(benchmarkCameraTimeMs(currentFrame));
        }
    }

    /** 在每帧末尾 perfTimer.endFrame() 之后调用，记录阶段采集逐帧耗时。 */
    public void onFrameEnd(PerformanceTimer perfTimer) {
        if (state == State.WARMUP) {
            // 世界加载界面的渲染耗时极短，不得计入预热。否则较慢的机器可能在地形出现前
            // 就用完预热帧，导致统计结果包含加载界面。
            if (isWorldLoadScreen(Minecraft.getInstance())) {
                if (!warmupHeldForLoadScreen) {
                    warmupHeldForLoadScreen = true;
                    LOGGER.info("Holding warmup at frame {}/{}: world-load screen still up ({})",
                            currentFrame, warmupFrames, describeCurrentScreen(Minecraft.getInstance()));
                }
                writeBenchmarkStatus("warmup", false);
                return;
            }
            if (warmupHeldForLoadScreen) {
                warmupHeldForLoadScreen = false;
                LOGGER.info("World-load screen dismissed; resuming warmup at frame {}/{}", currentFrame, warmupFrames);
            }
            currentFrame++;
            writeBenchmarkStatus("warmup", false);
            if (currentFrame >= warmupFrames) {
                LOGGER.info("Warmup complete, recording {} frames", recordFrames);
                emitSessionMarker("recording-start");
                state = State.RECORDING;
                currentFrame = 0;
                perfTimer.setBenchmarkMode(true); // 清空累加器，避免将预热数据带入记录。
                prepareScreenshotSchedule();
                allocateRecordingArrays(perfTimer);
                writeBenchmarkStatus("recording-start", true);
            }
            return;
        }

        if (state == State.RECORDING) {
            captureFrame(perfTimer);
            pendingFrameTimeIndex = currentFrame;
            currentFrame++;
            writeBenchmarkStatus("recording", false);
            if (currentFrame >= recordFrames) {
                emitSessionMarker("recording-end");
                finishAfterPendingFrameTime = true;
                writeBenchmarkStatus("recording-end", true);
            }
        }

        if (state == State.STILLS) {
            onStillShotFrameEnd();
            return;
        }
    }

    private void waitForProfilersBeforeExit() {
        if (postResultExitDelaySeconds <= 0) {
            return;
        }

        LOGGER.info("Benchmark complete; waiting {}s before JVM exit so profilers can drain...",
                postResultExitDelaySeconds);
        try {
            Thread.sleep(postResultExitDelaySeconds * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Profiler drain wait interrupted", e);
        }
    }

    private String sanitizeExitMode(String mode) {
        return "systemExit".equals(mode) ? "systemExit" : "halt";
    }

    private String sanitizeAutoTriggerMode(String mode) {
        return switch (mode) {
            case TRIGGER_MODE_PLAY, TRIGGER_MODE_STILLS -> mode;
            default -> TRIGGER_MODE_BENCHMARK;
        };
    }

    private void notifyPlayer(Minecraft client, String message) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal("[基准测试] " + message), false);
        }
    }

    private void exitProcess() {
        if ("systemExit".equals(exitMode)) {
            LOGGER.info("exitOnComplete=true, exiting JVM through System.exit(0)...");
            System.out.flush();
            System.err.flush();
            System.exit(0);
            return;
        }

        // 仅在明确要求快速退出时跳过世界保存、停止监听器和 GL 清理。
        // 此分支不执行常规 JVM 关闭和 DLL 卸载流程。
        LOGGER.info("exitOnComplete=true, halting JVM now...");
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(0);
    }

    /** 启动基准测试，按相机路径时长确定记录长度。 */
    public String start() {
        if (state != State.IDLE) {
            LOGGER.warn("Benchmark already in progress (state={})", state);
            return "正在运行基准测试（" + getStatus() + "）。";
        }
        if (cameraStorageKey != null
                && !cameraStorageKey.isBlank()
                && cameraController.loadedPathName() != null) {
            cameraPathName = cameraController.loadedPathName();
        }
        this.exitOnComplete = false;
        this.exitMode = "halt";
        this.postResultExitDelaySeconds = 0;
        this.disableWorldSaving = false;
        resetScreenshotConfig();
        if (cameraController.state() != CameraController.State.IDLE) {
            return "无法开始基准测试，" + cameraController.status() + "。";
        }
        configureCameraTarget();
        if (!prepareCameraPath()) {
            return "无法开始基准测试：" + cameraPreparationError;
        }
        this.warmupFrames = 1200;
        this.warmupLap = false;
        this.recordFrames = Math.max(totalPathFrames, 60);
        state = State.WAITING_FOR_WORLD;
        LOGGER.info("Benchmark started: warmup={}, record={} (from path length {}), path={}",
                warmupFrames, recordFrames, totalPathFrames, cameraPathName);
        return "基准测试已开始，将按固定时间步长采样 " + recordFrames + " 帧。";
    }

    /** 中止正在运行的基准测试。 */
    public void stop(PerformanceTimer perfTimer) {
        if (state == State.IDLE) return;
        LOGGER.info("Benchmark aborted at frame {}", currentFrame);
        state = State.IDLE;
        pendingFrameTimeIndex = -1;
        finishAfterPendingFrameTime = false;
        perfTimer.setBenchmarkMode(false);
        endStillShots(Minecraft.getInstance());
        writeBenchmarkStatus("aborted", true);
        restoreWorldSavingAfterBenchmark();
    }

    /** 离开世界时清除运行中和待启动的基准测试。 */
    public void onDisconnect(PerformanceTimer perfTimer) {
        if (state != State.IDLE || autoTriggerPending || worldJoinRequested) {
            LOGGER.info("Resetting benchmark state after disconnect (state={}, pending={}, joinRequested={})",
                    state, autoTriggerPending, worldJoinRequested);
        }
        perfTimer.setBenchmarkMode(false);
        restoreWorldSavingAfterBenchmark();
        endStillShots(Minecraft.getInstance());

        state = State.IDLE;
        currentFrame = 0;
        warmupHeldForLoadScreen = false;
        pendingFrameTimeIndex = -1;
        finishAfterPendingFrameTime = false;
        frameTimeNanos = null;
        sectionTimeNanos = null;
        counterValues = null;
        sectionCount = 0;
        counterCount = 0;
        jfrFlushed = false;
        clearPendingAutoBenchmark();
    }

    /** 释放上一世界尚在运行的测试，保留等待 QuickPlay 首次加入世界的空闲触发器。 */
    public void onWorldJoin(PerformanceTimer perfTimer) {
        if (state != State.IDLE) {
            onDisconnect(perfTimer);
        }
    }

    private void disableWorldSavingForBenchmark(Minecraft client) {
        if (!disableWorldSaving || worldSavingDisabled) return;

        MinecraftServer server = client.getSingleplayerServer();
        if (server == null) {
            LOGGER.debug("Benchmark requested world-save suppression, but no integrated server is available");
            return;
        }

        previousWorldSavingDisabled.clear();
        for (ServerLevel world : server.getAllLevels()) {
            previousWorldSavingDisabled.put(world, world.noSave);
            world.noSave = true;
        }

        worldSavingDisabled = true;
        LOGGER.info("Disabled integrated-server world saving during benchmark recording");
    }

    private void restoreWorldSavingAfterBenchmark() {
        if (!worldSavingDisabled) {
            disableWorldSaving = false;
            return;
        }

        for (Map.Entry<ServerLevel, Boolean> entry : previousWorldSavingDisabled.entrySet()) {
            entry.getKey().noSave = entry.getValue();
        }
        LOGGER.info("Restored integrated-server world saving after benchmark");

        previousWorldSavingDisabled.clear();
        worldSavingDisabled = false;
        disableWorldSaving = false;
    }

    public boolean isRunning() {
        return state != State.IDLE && state != State.COMPLETE;
    }

    public String getStatus() {
        return switch (state) {
            case IDLE -> "空闲";
            case WAITING_FOR_WORLD -> "等待世界加载";
            case WARMUP -> "预热 " + currentFrame + "/" + warmupFrames;
            case RECORDING -> "记录中 " + currentFrame + "/" + recordFrames;
            case STILLS -> stillShots == null
                    ? "静态截图"
                    : "静态截图 " + stillShots.capturedCount() + "/" + stillShots.totalCount();
            case COMPLETE -> "已完成";
        };
    }

    public String getTargetStatus() {
        return benchmarkWorldName.isEmpty() ? cameraPathName : benchmarkWorldName + "/" + cameraPathName;
    }

    private void resetBenchmarkStatus() {
        lastStatusHeartbeatMillis = 0L;
        statusSequence = 0L;
    }

    private void writeBenchmarkStatus(String phase, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastStatusHeartbeatMillis < STATUS_HEARTBEAT_INTERVAL_MS) {
            return;
        }
        lastStatusHeartbeatMillis = now;

        Minecraft client = Minecraft.getInstance();
        Path resultsDir = client.gameDirectory.toPath().resolve("benchmark").resolve("results");
        JsonObject status = new JsonObject();
        status.addProperty("schemaVersion", 1);
        status.addProperty("sequence", ++statusSequence);
        status.addProperty("timestampEpochMs", now);
        status.addProperty("state", state.name());
        status.addProperty("phase", phase);
        status.addProperty("currentFrame", currentFrame);
        status.addProperty("warmupFrames", warmupFrames);
        status.addProperty("recordFrames", recordFrames);
        status.addProperty("totalPathFrames", totalPathFrames);
        status.addProperty("cameraPathDurationMs", cameraController.durationMs());
        status.addProperty("cameraClock", "fixed-60hz");
        status.addProperty("pendingFrameTimeIndex", pendingFrameTimeIndex);
        status.addProperty("finishAfterPendingFrameTime", finishAfterPendingFrameTime);
        status.addProperty("benchmarkWorld", benchmarkWorldName);
        status.addProperty("cameraStorageKey", effectiveCameraStorageKey());
        status.addProperty("cameraPath", cameraPathName);

        LocalPlayer player = client.player;
        if (player != null) {
            JsonObject camera = new JsonObject();
            camera.addProperty("x", player.getX());
            camera.addProperty("y", player.getY());
            camera.addProperty("z", player.getZ());
            camera.addProperty("yaw", player.getYRot());
            camera.addProperty("pitch", player.getXRot());
            status.add("camera", camera);
        }

        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer != null && renderer.getChunkManager() != null) {
            ChunkManager.TerrainDiagnostics terrainDiag =
                    renderer.getChunkManager().getTerrainDiagnostics();
            JsonObject terrain = new JsonObject();
            terrain.addProperty("columns", terrainDiag.columns());
            terrain.addProperty("columnsPublished", terrainDiag.columnsPublished());
            terrain.addProperty("columnsWithGeometry", terrainDiag.columnsWithGeometry());
            terrain.addProperty("columnsMissingGeometry", terrainDiag.columnsMissingGeometry());
            terrain.addProperty("missingGeometrySections", terrainDiag.missingGeometrySections());
            terrain.addProperty("retainedPages", terrainDiag.retainedPages());
            terrain.addProperty("knownSections", terrainDiag.knownSections());
            terrain.addProperty("pendingBuilds", terrainDiag.pendingBuilds());
            terrain.addProperty("readyMeshes", terrainDiag.readyMeshes());
            terrain.addProperty("captureQueue", terrainDiag.captureQueue());
            terrain.addProperty("pendingMeshBytes", terrainDiag.pendingMeshBytes());
            status.add("terrain", terrain);
        }

        Path output = resultsDir.resolve(STATUS_FILE_NAME);
        Path temp = resultsDir.resolve(STATUS_FILE_NAME + ".tmp");
        try {
            Files.createDirectories(resultsDir);
            Gson gson = new GsonBuilder().create();
            try (Writer writer = Files.newBufferedWriter(temp)) {
                gson.toJson(status, writer);
            }
            moveBenchmarkStatus(temp, output);
        } catch (IOException e) {
            LOGGER.warn("Failed to write benchmark status heartbeat: {}", e.toString());
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private static void moveBenchmarkStatus(Path temp, Path output) throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                try {
                    Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException e) {
                lastError = e;
                if (attempt == 3) {
                    break;
                }
                try {
                    Thread.sleep(2L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw lastError;
    }

    private boolean prepareCameraPath() {
        if (!cameraController.loadForBenchmark(cameraPathName)) {
            totalPathFrames = 0;
            cameraPreparationError = cameraController.lastError();
            return false;
        }

        long durationMs = cameraController.durationMs();
        if (!isBenchmarkCameraDurationSupported(durationMs)) {
            totalPathFrames = 0;
            cameraPreparationError = "相机路径“" + cameraPathName + "”时长为 "
                    + durationMs + " 毫秒，60 Hz 基准测试最多支持 "
                    + MAX_BENCHMARK_CAMERA_DURATION_MS + " 毫秒。";
            return false;
        }

        totalPathFrames = benchmarkFrameCount(durationMs);
        cameraPreparationError = "";
        return true;
    }

    /**
     * 根据触发器指定相机存储目录。手动执行 {@code /rtx benchmark} 时没有测试资源键，
     * 使用相机控制器按世界划分的存储位置。
     */
    private void configureCameraTarget() {
        String storageKey = effectiveCameraStorageKey();
        if (storageKey.isEmpty()) {
            cameraController.clearManagedTarget();
            return;
        }
        cameraController.setManagedTarget(storageKey, cameraCanonicalDirectory, shotSetDirectory);
    }

    private String effectiveCameraStorageKey() {
        if (cameraStorageKey != null && !cameraStorageKey.isBlank()) {
            return cameraStorageKey;
        }
        return benchmarkWorldName.isEmpty()
                ? ""
                : CameraController.fixtureName(benchmarkWorldName, benchmarkWorldVersion);
    }

    /** 触发器中的相机原始目录，未指定时为 null。 */
    Path cameraCanonicalDirectory() {
        return cameraCanonicalDirectory;
    }

    /** 触发器中的场景名，手动测试时为空字符串。 */
    String benchmarkWorldName() {
        return benchmarkWorldName;
    }

    Path shotSetDirectory() {
        return shotSetDirectory;
    }

    String autoTriggerMode() {
        return autoTriggerMode;
    }

    String shotSetName() {
        return shotSetName;
    }

    List<String> shotFilter() {
        return List.copyOf(shotFilter);
    }

    StillShotSession.Settle shotSettle() {
        return shotSettle;
    }

    static int benchmarkFrameCount(long durationMs) {
        long clampedDurationMs = Math.max(0L, durationMs);
        long maxDurationMs = (Integer.MAX_VALUE - 1L) * 1_000L / BENCHMARK_CAMERA_HZ;
        if (clampedDurationMs >= maxDurationMs) {
            return Integer.MAX_VALUE;
        }
        long frameCount = (clampedDurationMs * BENCHMARK_CAMERA_HZ + 999L) / 1_000L + 1L;
        return (int) Math.max(2L, frameCount);
    }

    static boolean isBenchmarkCameraDurationSupported(long durationMs) {
        return durationMs >= 0L && durationMs <= MAX_BENCHMARK_CAMERA_DURATION_MS;
    }

    static long benchmarkCameraTimeMs(int frame) {
        return CameraController.fixed60TimeMs(frame);
    }

    /** 预热帧数包含按最高允许速度走完整条路径所需的帧数和末尾的稳定期。 */
    static int warmupLapFrames(int totalPathFrames) {
        return (int) Math.ceil(totalPathFrames / WARMUP_LAP_MAX_SPEED) + WARMUP_SETTLE_FRAMES;
    }

    /**
     * 返回预热帧 {@code warmupFrame} 对应的路径帧。扣除末尾稳定期后均匀分配路径，
     * 不超过 {@link #WARMUP_LAP_MAX_SPEED}；稳定期内停在第 0 帧。
     */
    static int warmupLapPathFrame(int warmupFrame, int warmupFrames, int totalPathFrames) {
        int settleFrames = Math.min(WARMUP_SETTLE_FRAMES, warmupFrames / 4);
        int lapFrames = warmupFrames - settleFrames;
        if (warmupFrame >= lapFrames) {
            return 0;
        }
        double speed = Math.min(WARMUP_LAP_MAX_SPEED, (double) totalPathFrames / Math.max(1, lapFrames));
        return (int) Math.min((long) (warmupFrame * speed), totalPathFrames - 1L);
    }

    public void onMinecraftRenderFrameEnd(long fullFrameNanos, PerformanceTimer perfTimer) {
        if (pendingFrameTimeIndex >= 0 && pendingFrameTimeIndex < recordFrames) {
            int completedFrame = pendingFrameTimeIndex;
            frameTimeNanos[completedFrame] = fullFrameNanos;
            pendingFrameTimeIndex = -1;
            captureScreenshotIfNeeded(completedFrame);
        }

        if (state == State.STILLS) {
            completePendingStillShot();
            return;
        }

        if (finishAfterPendingFrameTime) {
            finishAfterPendingFrameTime = false;
            finishBenchmark(perfTimer);
        }
    }

    private void finishBenchmark(PerformanceTimer perfTimer) {
        state = State.COMPLETE;
        perfTimer.setBenchmarkMode(false);
        writeBenchmarkStatus("finalizing", true);
        writeResults(perfTimer);
        logSummary(perfTimer);
        flushJfrRecording();  // 退出前将 JFR 数据写入磁盘。
        writeBenchmarkStatus("complete", true);
        if (exitOnComplete) {
            waitForProfilersBeforeExit();
            exitProcess();
        }
        restoreWorldSavingAfterBenchmark();
    }

    // 静态镜头

    /**
     * 按触发器指定的镜头集启动拍摄。沿用基准测试的世界加载、状态心跳与退出流程，
     * 由 {@link StillShotSession} 控制拍摄进度，相机控制器负责应用姿态。
     */
    private void startStillShots(Minecraft client) {
        List<StillShot> shots = cameraController.loadStillShots(shotSetName);
        if (shots == null) {
            rejectStillShots(client, cameraController.lastError());
            return;
        }
        if (!shotFilter.isEmpty()) {
            Set<String> wanted = new LinkedHashSet<>(shotFilter);
            shots.forEach(shot -> wanted.remove(shot.name()));
            if (!wanted.isEmpty()) {
                rejectStillShots(client,
                        "镜头集“" + shotSetName + "”中找不到镜头：" + String.join(", ", wanted));
                return;
            }
            shots.removeIf(shot -> !shotFilter.contains(shot.name()));
        }
        stillShots = new StillShotSession(shots, shotSettle);
        pendingStillShotWrites.set(0);
        stillShotWriteFailed.set(false);
        disableWorldSavingForBenchmark(client);
        resetBenchmarkStatus();
        state = State.STILLS;
        currentFrame = 0;
        hudHiddenBeforeStills = client.options.hideGui;
        client.options.hideGui = true;
        LOGGER.info("Still shot capture starting: {} shot(s) from set '{}', settle {}",
                shots.size(), shotSetName, shotSettle);
        writeBenchmarkStatus("stills-start", true);
    }

    /** 无法开始拍摄时发布 {@code stills-failed}，让工具停止等待，随后按正常完成流程退出。 */
    private void rejectStillShots(Minecraft client, String reason) {
        notifyPlayer(client, "无法拍摄静态截图：" + reason);
        LOGGER.error("Cannot capture still shots: {}", reason);
        writeBenchmarkStatus("stills-failed", true);
        if (exitOnComplete) {
            exitProcess();
        }
        clearPendingAutoBenchmark();
    }

    /**
     * 每个镜头仅设置一次服务端位置、天气、光线追踪和云层状态，不切换游戏模式。
     * 服务端传送可加载目标周边区块。每帧重新应用姿态与时间，避免重力和昼夜更替影响构图。
     */
    private void applyStillShotScene(Minecraft client, StillShot shot) {
        cameraController.teleportToStillShot(client, shot);
        MinecraftServer server = client.getSingleplayerServer();
        if (server != null) {
            boolean raining = shot.weather() != StillShot.Weather.CLEAR;
            boolean thundering = shot.weather() == StillShot.Weather.THUNDER;
            // 天气固定一个游戏日，避免在场景稳定前发生变化。
            server.execute(() -> server.overworld().setWeatherParameters(raining ? 0 : WEATHER_HOLD_TICKS,
                    raining ? WEATHER_HOLD_TICKS : 0, raining, thundering));
        }
        if (MinecraftRuntime.isRtxEnabled() != shot.rtxEnabled()) {
            MinecraftRuntime.setRtxEnabled(shot.rtxEnabled());
        }
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer != null && renderer.getCloudRenderer() != null) {
            renderer.getCloudRenderer().setProceduralClouds(shot.proceduralClouds());
        }
        LOGGER.info("Still shot '{}': teleported to {} {} {}, time {}, {}, rtx {}, procedural clouds {}",
                shot.name(), shot.x(), shot.y(), shot.z(), shot.timeOfDay(),
                shot.weather().wireName(), shot.rtxEnabled(), shot.proceduralClouds());
    }

    /**
     * 判断当前镜头是否稳定。此回调在 Remix 提交期间执行，路径追踪结果尚未写入原版帧缓冲，
     * 需等到 {@link #onMinecraftRenderFrameEnd} 才能读取正确画面。
     */
    private void onStillShotFrameEnd() {
        Minecraft client = Minecraft.getInstance();
        StillShot shot = stillShots.current();
        if (shot == null) {
            return;
        }
        captureStillShotAtFrameEnd = stillShots.onFrameEnd(isWorldLoadScreen(client), terrainIdle());
        writeBenchmarkStatus("stills:" + shot.name(), false);
    }

    /**
     * 拍摄已稳定的镜头并前进。{@link Screenshot} 在线程池中异步编码，必须等全部 PNG 写入完成，
     * 再允许退出，否则最后一张截图可能被截断。
     */
    private void completePendingStillShot() {
        Minecraft client = Minecraft.getInstance();
        if (captureStillShotAtFrameEnd) {
            captureStillShotAtFrameEnd = false;
            StillShot shot = stillShots.current();
            if (shot != null) {
                saveStillShot(client, shot);
                stillShots.advance();
            }
        }
        if (stillShots.isDone() && pendingStillShotWrites.get() == 0) {
            finishStillShots(client);
        }
    }

    /**
     * 确认没有待构建或发布的地形，采集队列已清空，所有已知列均已发布几何数据，
     * 并且上一帧以来没有新列到达。否则相邻区块包之间的短暂无任务状态可能被误判为加载完成。
     */
    private boolean terrainIdle() {
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer == null || renderer.getChunkManager() == null) {
            return true;
        }
        ChunkManager.TerrainDiagnostics terrain = renderer.getChunkManager().getTerrainDiagnostics();
        boolean columnsChanged = terrain.columns() != stillShotColumns;
        stillShotColumns = terrain.columns();
        return !columnsChanged
                && terrain.pendingBuilds() == 0
                && terrain.readyMeshes() == 0
                && terrain.captureQueue() == 0
                && terrain.columnsMissingGeometry() == 0;
    }

    private void saveStillShot(Minecraft client, StillShot shot) {
        Path benchmarkDir = client.gameDirectory.toPath().resolve("benchmark");
        try {
            Files.createDirectories(benchmarkDir);
        } catch (IOException e) {
            LOGGER.warn("Failed to create benchmark directory", e);
            stillShotWriteFailed.set(true);
            return;
        }
        RemixRenderer renderer = MinecraftRuntime.renderer();
        LOGGER.info("Still shot '{}' settled after {} frames; capturing (terrain {}; screen {}, game mode {})",
                shot.name(),
                stillShots.framesSinceApply(),
                renderer != null && renderer.getChunkManager() != null
                        ? renderer.getChunkManager().getTerrainDiagnostics()
                        : "unavailable",
                describeCurrentScreen(client),
                client.gameMode == null ? "unknown" : client.gameMode.getPlayerMode());
        Path written = benchmarkDir.resolve("screenshots").resolve(shot.name() + ".png");
        pendingStillShotWrites.incrementAndGet();
        Screenshot.grab(
                benchmarkDir.toFile(),
                shot.name() + ".png",
                client.getMainRenderTarget(),
                text -> {
                    // 编码结束后在 I/O 线程检查文件，以实际写入结果为准。
                    LOGGER.info("Screenshot: {}", text.getString());
                    if (!Files.isRegularFile(written)) {
                        stillShotWriteFailed.set(true);
                    }
                    pendingStillShotWrites.decrementAndGet();
                }
        );
    }

    private void finishStillShots(Minecraft client) {
        state = State.COMPLETE;
        boolean failed = stillShotWriteFailed.get();
        LOGGER.info("Still shot capture {}: {} shot(s)", failed ? "finished with a failed write" : "complete",
                stillShots.totalCount());
        endStillShots(client);
        writeBenchmarkStatus(failed ? "stills-failed" : "stills-complete", true);
        if (exitOnComplete) {
            exitProcess();
        }
        restoreWorldSavingAfterBenchmark();
    }

    /** 恢复 HUD 并释放拍摄会话，完成、中止和断开连接时共用。 */
    private void endStillShots(Minecraft client) {
        if (stillShots == null) {
            return;
        }
        if (client != null && client.options != null) {
            client.options.hideGui = hudHiddenBeforeStills;
        }
        stillShots = null;
        stillShotColumns = -1;
        captureStillShotAtFrameEnd = false;
    }

    // 数据采集

    private void allocateRecordingArrays(PerformanceTimer perfTimer) {
        sectionCount = perfTimer.getSectionCount();
        counterCount = perfTimer.getCounterCount();
        frameTimeNanos = new long[recordFrames];
        sectionTimeNanos = new long[sectionCount][recordFrames];
        counterValues = new long[counterCount][recordFrames];
        pendingFrameTimeIndex = -1;
        finishAfterPendingFrameTime = false;
    }

    private void captureFrame(PerformanceTimer perfTimer) {
        if (currentFrame >= recordFrames) return;
        for (int i = 0; i < sectionCount; i++) {
            sectionTimeNanos[i][currentFrame] = perfTimer.getSectionTimeNanos(i);
        }
        for (int i = 0; i < counterCount; i++) {
            counterValues[i][currentFrame] = perfTimer.getCounterValue(i);
        }
    }

    // 截图

    private void resetScreenshotConfig() {
        screenshotFrameCount = 5;
        screenshotInterval = 0;
        explicitScreenshotFrames.clear();
        scheduledScreenshotFrames.clear();
        capturedScreenshotFrames.clear();
    }

    private void configureScreenshots(JsonObject config) {
        resetScreenshotConfig();

        if (config.has("screenshots") && config.get("screenshots").isJsonObject()) {
            JsonObject screenshots = config.getAsJsonObject("screenshots");
            screenshotFrameCount = getNonNegativeInt(screenshots, "count", screenshotFrameCount);
            screenshotInterval = getNonNegativeInt(screenshots, "interval", screenshotInterval);
            readScreenshotFrames(screenshots.get("frames"));
        }

        screenshotFrameCount = getNonNegativeInt(config, "screenshotFrameCount", screenshotFrameCount);
        screenshotFrameCount = getNonNegativeInt(config, "screenshotCount", screenshotFrameCount);
        screenshotInterval = getNonNegativeInt(config, "screenshotInterval", screenshotInterval);
        readScreenshotFrames(config.get("screenshotFrames"));
    }

    private int getNonNegativeInt(JsonObject config, String key, int defaultValue) {
        if (!config.has(key) || config.get(key).isJsonNull()) {
            return defaultValue;
        }
        return Math.max(0, config.get(key).getAsInt());
    }

    private void readScreenshotFrames(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (!element.isJsonArray()) {
            throw new IllegalArgumentException("screenshotFrames must be an array");
        }
        for (JsonElement frameElement : element.getAsJsonArray()) {
            int frame = frameElement.getAsInt();
            if (frame < 0) {
                throw new IllegalArgumentException("screenshot frame numbers must be zero or greater");
            }
            explicitScreenshotFrames.add(frame);
        }
    }

    private void prepareScreenshotSchedule() {
        scheduledScreenshotFrames.clear();
        capturedScreenshotFrames.clear();
        if (recordFrames <= 0) {
            return;
        }

        int evenlySpacedCount = Math.min(screenshotFrameCount, recordFrames);
        if (evenlySpacedCount == 1) {
            scheduledScreenshotFrames.add(recordFrames / 2);
        } else if (evenlySpacedCount > 1) {
            for (int i = 0; i < evenlySpacedCount; i++) {
                int frame = (int) Math.round(i * (recordFrames - 1) / (double) (evenlySpacedCount - 1));
                scheduledScreenshotFrames.add(frame);
            }
        }

        if (screenshotInterval > 0) {
            for (int frame = 0; frame < recordFrames; frame += screenshotInterval) {
                scheduledScreenshotFrames.add(frame);
            }
        }

        for (int frame : explicitScreenshotFrames) {
            if (frame < recordFrames) {
                scheduledScreenshotFrames.add(frame);
            } else {
                LOGGER.warn("Ignoring screenshot frame {} outside recording range 0..{}",
                        frame, recordFrames - 1);
            }
        }

        if (!scheduledScreenshotFrames.isEmpty()) {
            LOGGER.info("Benchmark screenshots scheduled at recording frames {}", scheduledScreenshotFrames);
        }
    }

    private JsonArray screenshotFrameArray(Collection<Integer> frames) {
        JsonArray array = new JsonArray();
        for (int frame : frames) {
            array.add(frame);
        }
        return array;
    }

    private void captureScreenshotIfNeeded(int frame) {
        if (!scheduledScreenshotFrames.contains(frame)) return;
        if (!capturedScreenshotFrames.add(frame)) return;

        Minecraft client = Minecraft.getInstance();
        // 原版截图接口会在传入目录下再创建 screenshots 子目录，因此传入 benchmark 目录。
        Path benchmarkDir = client.gameDirectory.toPath().resolve("benchmark");
        try {
            Files.createDirectories(benchmarkDir);
        } catch (IOException e) {
            LOGGER.warn("Failed to create benchmark directory", e);
            return;
        }

        String filename = String.format("frame_%04d.png", frame);
        Screenshot.grab(
                benchmarkDir.toFile(),
                filename,
                client.getMainRenderTarget(),
                text -> LOGGER.info("Screenshot: {}", text.getString())
        );
    }

    // 结果输出

    /** 按采集顺序保存每个记录帧的值。 */
    private JsonArray frameSeries(long[] values) {
        JsonArray series = new JsonArray();
        for (int f = 0; f < recordFrames; f++) series.add(values[f]);
        return series;
    }

    private void writeResults(PerformanceTimer perfTimer) {
        Minecraft client = Minecraft.getInstance();
        Path resultsDir = client.gameDirectory.toPath().resolve("benchmark").resolve("results");
        try {
            Files.createDirectories(resultsDir);
        } catch (IOException e) {
            LOGGER.error("Failed to create results directory", e);
            return;
        }

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        String filename = gitCommit + "_" + timestamp + ".json";
        Path outputFile = resultsDir.resolve(filename);

        JsonObject root = new JsonObject();

        // 元数据
        JsonObject metadata = new JsonObject();
        metadata.addProperty("gitCommit", gitCommit);
        metadata.addProperty("gitBranch", gitBranch);
        metadata.addProperty("timestamp", LocalDateTime.now().toString());
        metadata.addProperty("modVersion", MinecraftRuntime.modVersion());
        metadata.addProperty("modLoader", MinecraftPlatform.services().loaderId());
        metadata.addProperty("warmupFrames", warmupFrames);
        metadata.addProperty("warmupLap", warmupLap);
        metadata.addProperty("recordFrames", recordFrames);
        metadata.addProperty("benchmarkWorld", benchmarkWorldName);
        metadata.addProperty("cameraStorageKey", effectiveCameraStorageKey());
        metadata.addProperty("cameraPath", cameraPathName);
        metadata.addProperty("cameraPathDurationMs", cameraController.durationMs());
        metadata.addProperty("cameraClock", "fixed-60hz");
        metadata.addProperty("cameraSampleRateHz", BENCHMARK_CAMERA_HZ);
        metadata.addProperty(
                "tracyJavaMaxDepth",
                System.getProperty("rtxremix.profile.tracyJavaMaxDepth", "unlimited"));
        metadata.addProperty("postResultExitDelaySeconds", postResultExitDelaySeconds);
        metadata.addProperty("benchmarkExitMode", exitMode);
        metadata.addProperty("frameTimeSource", "MinecraftClient.render");
        metadata.addProperty("screenshotFrameCount", screenshotFrameCount);
        metadata.addProperty("screenshotInterval", screenshotInterval);
        metadata.add("screenshotFrames", screenshotFrameArray(scheduledScreenshotFrames));
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null && mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT) != null) {
            metadata.addProperty("worldName", mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).getParent().getFileName().toString());
        }
        // 启动器在结果目录中记录的运行时版本，可缺省。
        try {
            Path dxvkVersionFile = mc.gameDirectory.toPath().resolve("benchmark").resolve("dxvk_version.txt");
            if (Files.exists(dxvkVersionFile)) {
                metadata.addProperty("dxvkRemixVersion", Files.readString(dxvkVersionFile).trim());
            }
        } catch (IOException e) {
            LOGGER.debug("Could not read the dxvk-remix version file", e);
        }
        metadata.addProperty("resolution", mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
        metadata.addProperty("windowResolution", mc.getWindow().getScreenWidth() + "x" + mc.getWindow().getScreenHeight());
        metadata.addProperty("fullscreen", mc.getWindow().isFullscreen());
        metadata.addProperty("monitorAvailable", mc.getWindow().findBestMonitor() != null);
        metadata.addProperty("renderDistance", mc.options.renderDistance().get());
        metadata.addProperty("simulationDistance", mc.options.simulationDistance().get());
        metadata.addProperty("fov", mc.options.fov().get());
        metadata.addProperty("graphicsMode", mc.options.graphicsMode().get().toString());
        metadata.addProperty("entityDistanceScaling", mc.options.entityDistanceScaling().get());
        root.add("metadata", metadata);

        // 系统信息
        JsonObject system = new JsonObject();
        try {
            system.addProperty("gpu", GL11.glGetString(GL11.GL_RENDERER));
            system.addProperty("gpuVendor", GL11.glGetString(GL11.GL_VENDOR));
            system.addProperty("glVersion", GL11.glGetString(GL11.GL_VERSION));
        } catch (Exception e) {
            system.addProperty("gpu", "unknown");
        }
        system.addProperty("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        system.addProperty("cpu", getCpuName());
        system.addProperty("javaVersion", System.getProperty("java.version"));
        Runtime rt = Runtime.getRuntime();
        system.addProperty("availableProcessors", rt.availableProcessors());
        system.addProperty("maxHeapMb", rt.maxMemory() / (1024 * 1024));
        system.addProperty("totalSystemMemoryMb", getSystemMemoryMb());
        root.add("system", system);

        // 统计摘要
        JsonObject summary = new JsonObject();
        SampleStats frame = SampleStats.of(frameTimeNanos, recordFrames);
        double avgNanos = frame.avgNanos();

        summary.addProperty("avgFrameTimeMs", round(avgNanos / 1_000_000.0));
        summary.addProperty("minFrameTimeMs", round(frame.minNanos() / 1_000_000.0));
        summary.addProperty("maxFrameTimeMs", round(frame.maxNanos() / 1_000_000.0));
        // p1 表示最慢的 1% 帧，对应帧耗时的第 99 百分位。
        summary.addProperty("p1FrameTimeMs", round(frame.p99Nanos() / 1_000_000.0));
        summary.addProperty("avgFps", round(1_000_000_000.0 / avgNanos));
        summary.addProperty("stddevFrameTimeMs", round(frame.stddevNanos() / 1_000_000.0));
        summary.addProperty("cvPct", round(frame.cvPct()));

        // 各阶段耗时摘要
        JsonObject sections = new JsonObject();
        for (int i = 0; i < sectionCount; i++) {
            SampleStats stats = SampleStats.of(sectionTimeNanos[i], recordFrames);

            JsonObject sec = new JsonObject();
            sec.addProperty("avgMs", round(stats.avgNanos() / 1_000_000.0));
            sec.addProperty("pct", round(stats.pctOfFrame(avgNanos)));
            sec.addProperty("minMs", round(stats.minNanos() / 1_000_000.0));
            sec.addProperty("p50Ms", round(stats.p50Nanos() / 1_000_000.0));
            sec.addProperty("p95Ms", round(stats.p95Nanos() / 1_000_000.0));
            sec.addProperty("p99Ms", round(stats.p99Nanos() / 1_000_000.0));
            sec.addProperty("maxMs", round(stats.maxNanos() / 1_000_000.0));
            sections.add(perfTimer.getSectionName(i), sec);
        }
        summary.add("sections", sections);

        // 各计数器摘要
        JsonObject counters = new JsonObject();
        for (int i = 0; i < counterCount; i++) {
            long total = 0;
            for (int f = 0; f < recordFrames; f++) total += counterValues[i][f];
            JsonObject ctr = new JsonObject();
            ctr.addProperty("avg", round(total / (double) recordFrames));
            counters.add(perfTimer.getCounterName(i), ctr);
        }
        summary.add("counters", counters);
        root.add("summary", summary);

        // 逐帧原始数据与上方摘要共用样本，可据此将耗时尖峰定位到具体阶段和计数器。
        root.add("perFrame", frameSeries(frameTimeNanos));

        JsonObject perFrameSections = new JsonObject();
        for (int i = 0; i < sectionCount; i++) {
            perFrameSections.add(perfTimer.getSectionName(i), frameSeries(sectionTimeNanos[i]));
        }
        root.add("perFrameSections", perFrameSections);

        JsonObject perFrameCounters = new JsonObject();
        for (int i = 0; i < counterCount; i++) {
            perFrameCounters.add(perfTimer.getCounterName(i), frameSeries(counterValues[i]));
        }
        root.add("perFrameCounters", perFrameCounters);

        // 测试工具将 JSON 视为成功信号，随后可能终止进程，因此必须等 JFR 写入磁盘后再发布结果。
        flushJfrRecording();

        // 写入 JSON
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try (Writer writer = Files.newBufferedWriter(outputFile)) {
            gson.toJson(root, writer);
            LOGGER.info("Benchmark results written to: {}", outputFile);
        } catch (IOException e) {
            LOGGER.error("Failed to write benchmark results", e);
        }
    }

    private void logSummary(PerformanceTimer perfTimer) {
        SampleStats frame = SampleStats.of(frameTimeNanos, recordFrames);
        double avgNanos = frame.avgNanos();

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("\n=== Benchmark Complete (%d frames) ===\n", recordFrames));
        sb.append(String.format("  Branch:   %s (%s)\n", gitBranch, gitCommit));
        sb.append(String.format("  GPU:      %s\n", GL11.glGetString(GL11.GL_RENDERER)));
        sb.append(String.format("  CPU:      %s\n", getCpuName()));
        sb.append(String.format("  Memory:   %d MB | Heap: %d MB\n", getSystemMemoryMb(), Runtime.getRuntime().maxMemory() / (1024 * 1024)));
        sb.append(String.format("  World:    %s | Path: %s | Warmup: %d frames\n",
                benchmarkWorldName, cameraPathName, warmupFrames));
        sb.append(String.format("\n  %-20s %10s %10s %10s %8s\n", "", "avg", "min", "max", ""));
        sb.append(String.format("  %-20s %9.2fms %9.2fms %9.2fms\n",
                "Frame time",
                avgNanos / 1_000_000.0,
                frame.minNanos() / 1_000_000.0,
                frame.maxNanos() / 1_000_000.0));
        sb.append(String.format("  %-20s %9.1f   %9.1f   %9.1f\n",
                "FPS",
                1_000_000_000.0 / avgNanos,
                1_000_000_000.0 / frame.maxNanos(),
                1_000_000_000.0 / frame.minNanos()));
        sb.append(String.format("  %-20s %9.2fms (99th percentile)\n",
                "P1 frame time",
                frame.p99Nanos() / 1_000_000.0));
        double stddevMs = frame.stddevNanos() / 1_000_000.0;
        double cvPct = frame.cvPct();
        sb.append(String.format("  %-20s %9.2fms (CV: %.1f%%)\n", "Stddev", stddevMs, cvPct));

        sb.append("\n  Sections:              avg       p50       p99       max\n");
        for (int i = 0; i < sectionCount; i++) {
            SampleStats stats = SampleStats.of(sectionTimeNanos[i], recordFrames);
            sb.append(String.format("  %-20s %7.2fms %7.2fms %7.2fms %7.2fms  (%5.1f%%)\n",
                    perfTimer.getSectionName(i),
                    stats.avgNanos() / 1_000_000.0,
                    stats.p50Nanos() / 1_000_000.0,
                    stats.p99Nanos() / 1_000_000.0,
                    stats.maxNanos() / 1_000_000.0,
                    stats.pctOfFrame(avgNanos)));
        }

        sb.append("\n  Counters:\n");
        for (int i = 0; i < counterCount; i++) {
            long total = 0, min = Long.MAX_VALUE, max = 0;
            for (int f = 0; f < recordFrames; f++) {
                long v = counterValues[i][f];
                total += v;
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
            sb.append(String.format("  %-20s avg=%-8.1f min=%-6d max=%-6d\n",
                    perfTimer.getCounterName(i),
                    total / (double) recordFrames,
                    min, max));
        }

        sb.append("==========================================");
        LOGGER.info(sb.toString());
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    /** 在升序数组中按截断下标取百分位数，不做插值。 */
    private static long percentile(long[] sortedNanos, double fraction) {
        int index = Math.min((int) (sortedNanos.length * fraction), sortedNanos.length - 1);
        return sortedNanos[index];
    }

    /** 计算整帧或单个阶段逐帧样本的分布。平均耗时相同的两个阶段，慢帧占比仍可能相差很大。 */
    private record SampleStats(double avgNanos, long minNanos, long maxNanos,
                               long p50Nanos, long p95Nanos, long p99Nanos,
                               double stddevNanos) {

        /** 排序副本，保留原数组的采集顺序供 perFrame 使用。 */
        static SampleStats of(long[] samples, int count) {
            long[] sorted = Arrays.copyOf(samples, count);
            Arrays.sort(sorted);
            long total = 0;
            for (int i = 0; i < count; i++) total += sorted[i];
            double avg = total / (double) count;
            double variance = 0;
            for (int i = 0; i < count; i++) {
                double diff = sorted[i] - avg;
                variance += diff * diff;
            }
            return new SampleStats(avg, sorted[0], sorted[count - 1],
                    percentile(sorted, 0.50), percentile(sorted, 0.95), percentile(sorted, 0.99),
                    Math.sqrt(variance / count));
        }

        double pctOfFrame(double avgFrameNanos) {
            return avgFrameNanos > 0 ? (avgNanos / avgFrameNanos) * 100.0 : 0;
        }

        double cvPct() {
            return avgNanos > 0 ? (stddevNanos / avgNanos) * 100.0 : 0;
        }
    }

    /** 通过 WMIC 读取处理器型号。 */
    private static String getCpuName() {
        try {
            ProcessBuilder pb = new ProcessBuilder("wmic", "cpu", "get", "Name", "/value");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output = new String(p.getInputStream().readAllBytes());
            p.waitFor();
            for (String line : output.split("\n")) {
                line = line.trim();
                if (line.startsWith("Name=")) {
                    return line.substring(5).trim();
                }
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            LOGGER.debug("Could not read the CPU name from wmic", e);
        }
        return System.getProperty("os.arch");
    }

    /** 通过 Windows 管理规范读取物理内存总量，失败时返回 -1。 */
    private static long getSystemMemoryMb() {
        try {
            ProcessBuilder pb = new ProcessBuilder("wmic", "ComputerSystem", "get", "TotalPhysicalMemory", "/value");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output = new String(p.getInputStream().readAllBytes());
            p.waitFor();
            for (String line : output.split("\n")) {
                line = line.trim();
                if (line.startsWith("TotalPhysicalMemory=")) {
                    return Long.parseLong(line.split("=")[1].trim()) / (1024 * 1024);
                }
            }
        } catch (IOException | InterruptedException | NumberFormatException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            LOGGER.debug("Could not read the total physical memory from wmic", e);
        }
        return -1;
    }

    // 会话标记与 JFR 写入

    @Name("minecraft.Benchmark.SessionMarker")
    @Label("Benchmark Session Marker")
    static class SessionMarkerEvent extends Event {
        @Label("Marker")
        String marker;
    }

    /** 同时发送 Tracy 标记和 JFR 事件，方便后处理工具定位记录区间。 */
    void emitSessionMarker(String marker) {
        try {
            ProfileScope.markTracyZone("benchmark." + marker);
            ProfileScope.message("benchmark." + marker);
        } catch (Throwable ignored) {
            // 在未加载 d3d9.dll 的单元测试中可能无法使用 Tracy。
        }
        try {
            SessionMarkerEvent e = new SessionMarkerEvent();
            e.marker = marker;
            e.commit();
        } catch (Throwable ignored) {
            // 当前未启动 JFR 记录。
        }
    }

    /** 将当前 JFR 记录刷新到配置的文件，避免随后强制终止进程造成数据丢失。未启动记录时无需处理。 */
    void flushJfrRecording() {
        if (jfrFlushed) return;

        try {
            Path configuredPath = configuredJfrPath();
            for (Recording r : FlightRecorder.getFlightRecorder().getRecordings()) {
                Path dest = configuredPath != null ? configuredPath : r.getDestination();
                if (dest != null) {
                    Path parent = dest.toAbsolutePath().getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    if (r.getState() == RecordingState.RUNNING) {
                        r.stop();
                    }
                    r.dump(dest);
                    LOGGER.info("JFR recording flushed to {}", dest);
                    jfrFlushed = true;
                    return;
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("JFR flush failed (may be expected if no recording active)", t);
        }
    }

    private Path configuredJfrPath() {
        String path = System.getProperty("rtxremix.benchmark.jfrPath", "").trim();
        if (path.isEmpty()) return null;
        return Path.of(path);
    }

}
