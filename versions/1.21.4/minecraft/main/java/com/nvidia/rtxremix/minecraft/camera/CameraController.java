/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.camera;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 按世界录制和回放基于时间的相机路径。
 * 录制按客户端刻采样，合并短时间内连续补算的采样点。交互回放按渲染帧采样，
 * 默认时钟平滑孤立的卡顿，fixed-60 模式则每个有效渲染帧推进一个固定时间步长。
 * 只有玩家和世界均可用且游戏未暂停时才计时。
 * 回放和基准测试共用客户端玩家相机。每次应用姿态时将速度清零，并按需设置录制的世界时间。
 */
public final class CameraController {

    public enum State {
        IDLE,
        ARMED,
        RECORDING,
        PLAYING,
        PAUSED
    }

    private record ManagedTarget(String storageKey, Path canonicalDirectory, Path shotDirectory) {}

    private record StorageTargets(Path runtimeDirectory, Path canonicalDirectory, Path shotDirectory) {}

    private static final Logger LOGGER = LoggerFactory.getLogger(CameraController.class);
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;
    private static final long MINECRAFT_DAY_TICKS = 24_000L;
    static final long MIN_RECORDING_WAYPOINT_INTERVAL_MS = 25L;
    private static final String FIXTURE_SUBDIRECTORY = "fixture";
    private static final String STILL_SHOT_SUFFIX = ".shots.json";
    private static final String RESERVED_SHOT_SET_NAME_SUFFIX = ".shots";

    private final LongSupplier nanoTimeSource;

    private State state = State.IDLE;
    private ManagedTarget managedTarget;
    private String armedPathName;
    private String loadedPathName;
    private CameraPath loadedPath;
    private String lastError = "";

    private final List<CameraPath.Waypoint> recordedWaypoints = new ArrayList<>();
    private StorageTargets recordingTargets;
    private long recordingElapsedNanos;
    private long recordingLastNanos;
    private boolean recordingClockActive;
    private int recordingHudTicks;

    private final InteractivePlaybackTimeline playbackTimeline =
            new InteractivePlaybackTimeline();
    private long playbackLastNanos;

    /** 使用 {@link System#nanoTime()} 计时。 */
    public CameraController() {
        this(System::nanoTime);
    }

    /** 允许调用方提供单调递增的纳秒时钟。 */
    public CameraController(LongSupplier nanoTimeSource) {
        this.nanoTimeSource = Objects.requireNonNull(nanoTimeSource, "nanoTimeSource");
    }

    /** 按客户端刻推进相机录制。 */
    public void onClientTick(Minecraft client) {
        long now = nowNanos();

        if (state == State.RECORDING) {
            if (!isActive(client)) {
                suspendRecordingClock(now);
            } else {
                advanceRecordingClock(now);
                long elapsedMs = recordingElapsedMs();
                CameraPath.Waypoint lastWaypoint = recordedWaypoints.getLast();
                if (elapsedMs > lastWaypoint.timeMs()) {
                    storeRecordingWaypoint(
                            recordedWaypoints,
                            captureWaypoint(client.player, elapsedMs, client)
                    );
                }
            }
            recordingHudTicks++;
            if (client.player != null && recordingHudTicks % 20 == 0) {
                client.player.displayClientMessage(Component.literal(status()), true);
            }
        }

        // 切换界面和世界时，客户端刻仍在继续，但渲染回调可能停止。
        // 此处重置时钟，避免恢复回放的首帧计入这段时间。
        if (state == State.PLAYING && !isActive(client)) {
            suspendPlaybackClock(now);
        }
    }

    /** 在渲染帧回调中推进交互回放。 */
    public void onFrameStart(Minecraft client) {
        long now = nowNanos();

        // 即使 20 Hz 的录制时钟尚未推进，也要及时响应暂停操作。
        if (state == State.RECORDING && !isActive(client)) {
            suspendRecordingClock(now);
        }

        if (state != State.PLAYING) {
            return;
        }
        if (!isActive(client)) {
            suspendPlaybackClock(now);
            return;
        }

        long rawFrameNanos = monotonicDelta(now, playbackLastNanos);
        long positionMs = playbackTimeline.advanceFrame(rawFrameNanos, durationMs());
        playbackLastNanos = now;

        long durationMs = durationMs();
        applyLoadedPath(client, positionMs);
        if (positionMs >= durationMs) {
            state = State.IDLE;
            LOGGER.info("Camera playback '{}' completed at {} ms using {}",
                    loadedPathName, durationMs, playbackTimeline.mode().commandName());
            return;
        }
    }

    /**
     * 选用调用方提供的基准测试或演示世界存储位置。
     * 测试工具负责指定运行时存储键和可选的相机路径副本目录。
     * 镜头集的生命周期独立于世界，因此另有独立的存储目录。
     */
    public void setManagedTarget(String storageKey, Path canonicalDirectory, Path shotDirectory) {
        String normalizedKey = requireManagedComponent(storageKey, "相机存储键");
        ManagedTarget nextTarget = new ManagedTarget(
                normalizedKey, normalizeDirectory(canonicalDirectory), normalizeDirectory(shotDirectory));
        if (!nextTarget.equals(managedTarget)) {
            unloadPlayback();
        }
        managedTarget = nextTarget;
    }

    private static Path normalizeDirectory(Path directory) {
        return directory == null ? null : directory.toAbsolutePath().normalize();
    }

    public void clearManagedTarget() {
        if (managedTarget != null) {
            unloadPlayback();
        }
        managedTarget = null;
    }

    /** 离开世界时清空所有相机状态。 */
    public void resetSession() {
        state = State.IDLE;
        managedTarget = null;
        armedPathName = null;
        recordedWaypoints.clear();
        recordingTargets = null;
        resetRecordingClock();
        recordingHudTicks = 0;
        unloadPlayback();
        clearError();
    }

    /** 返回托管世界对应的目录名。 */
    public static String fixtureName(String worldName, String worldVersion) {
        String safeWorld = requireManagedComponent(worldName, "世界名称");
        String version = worldVersion == null ? "" : worldVersion.trim();
        if (version.isEmpty()) {
            return safeWorld;
        }
        String safeVersion = requireManagedComponent(version, "世界版本");
        String versionSuffix = "_" + safeVersion;
        return safeWorld.endsWith(versionSuffix) ? safeWorld : safeWorld + versionSuffix;
    }

    /** 为普通单人或多人世界生成安全的存储键。托管世界使用 {@link #fixtureName(String, String)}。 */
    public static String deriveWorldKey(Minecraft client) {
        if (client == null) {
            return "unknown-world";
        }

        MinecraftServer server = client.getSingleplayerServer();
        if (server != null) {
            Path saveRoot = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            Path saveFolder = saveRoot.getFileName();
            String identity = saveFolder == null
                    ? server.getWorldData().getLevelName()
                    : saveFolder.toString();
            return safePathComponent(identity, "singleplayer-world");
        }

        ServerData serverInfo = client.getCurrentServer();
        if (serverInfo != null) {
            String serverIdentity = serverInfo.ip;
            if (serverIdentity == null || serverIdentity.isBlank()) {
                serverIdentity = serverInfo.name;
            }
            return "server-" + safePathComponent(serverIdentity, "multiplayer-world");
        }

        if (client.level != null) {
            return "world-" + safePathComponent(
                    client.level.dimension().location().toString(),
                    "unknown-dimension"
            );
        }
        return "unknown-world";
    }

    /** 准备录制指定路径，等待玩家单独按下 R 键。 */
    public String arm(String name) {
        String normalizedName = normalizeCameraName(name);
        if (normalizedName == null) {
            return lastError;
        }
        if (state == State.RECORDING) {
            return fail("正在录制相机路径，请先保存或取消当前录制。");
        }
        if (state == State.PLAYING || state == State.PAUSED) {
            return fail("正在回放相机路径，请先停止回放。");
        }

        armedPathName = normalizedName;
        recordedWaypoints.clear();
        recordingTargets = null;
        resetRecordingClock();
        state = State.ARMED;
        clearError();
        return "相机路径“" + armedPathName
                + "”已准备就绪。按 R 开始录制，再按 R 保存。";
    }

    /** 开始录制并准确采集零时刻的姿态。 */
    public String startRecording() {
        if (state != State.ARMED || armedPathName == null) {
            return fail("请先运行 /rtx camera record <名称> 准备录制。");
        }

        Minecraft client = Minecraft.getInstance();
        if (!isActive(client)) {
            return fail("游戏已暂停或玩家和世界尚未加载，无法开始录制。");
        }

        recordedWaypoints.clear();
        recordedWaypoints.add(captureWaypoint(client.player, 0L, client));
        recordingTargets = storageTargets(client);
        recordingElapsedNanos = 0L;
        recordingLastNanos = nowNanos();
        recordingClockActive = true;
        recordingHudTicks = 0;
        state = State.RECORDING;
        clearError();
        LOGGER.info("Camera recording '{}' started in {}", armedPathName, recordingTargets.runtimeDirectory());
        return "正在录制相机路径“" + armedPathName + "”。再按 R 保存。";
    }

    /**
     * 合并近乎同时发生的补算刻并保存录制结果。
     * 按实际累计的有效时间记录最终姿态。若最后一次采样时间相同，
     * 则用保存时的姿态替换该采样点。
     */
    public String saveRecording() {
        if (state != State.RECORDING) {
            return fail("当前没有正在录制的相机路径。");
        }

        Minecraft client = Minecraft.getInstance();
        if (!hasPlayerAndWorld(client)) {
            return fail("玩家和世界加载完毕后才能保存相机路径。");
        }

        long now = nowNanos();
        if (isActive(client)) {
            advanceRecordingClock(now);
        } else {
            suspendRecordingClock(now);
        }
        captureExactFinalWaypoint(client);

        if (recordedWaypoints.size() < 2
                || recordedWaypoints.getLast().timeMs() <= recordedWaypoints.getFirst().timeMs()) {
            return fail("录制时间太短，请移动一段距离后再保存。");
        }

        final CameraPath path;
        final String json;
        try {
            path = new CameraPath(recordedWaypoints);
            json = CameraPathCodec.toJson(path);
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to finalize camera recording '{}'", armedPathName, e);
            return fail("无法完成相机路径录制：" + safeExceptionMessage(e));
        }

        StorageTargets targets = recordingTargets != null ? recordingTargets : storageTargets(client);
        Path runtimeFile = targets.runtimeDirectory().resolve(armedPathName + ".json");
        try {
            writeAtomically(runtimeFile, json);
        } catch (IOException e) {
            LOGGER.warn("Failed to save camera recording '{}' to {}", armedPathName, runtimeFile, e);
            return fail("无法将相机路径“" + armedPathName + "”保存到 " + runtimeFile + "："
                    + safeExceptionMessage(e));
        }

        Path canonicalFile = null;
        String canonicalWarning = null;
        if (targets.canonicalDirectory() != null
                && Files.isDirectory(targets.canonicalDirectory().getParent())) {
            Path canonicalCandidate = targets.canonicalDirectory().resolve(armedPathName + ".json");
            try {
                writeAtomically(canonicalCandidate, json);
                canonicalFile = canonicalCandidate;
            } catch (IOException e) {
                canonicalWarning = "。运行时副本已保存，写入测试资源目录失败："
                        + safeExceptionMessage(e);
                LOGGER.warn("Saved runtime camera '{}', but failed to update {}",
                        armedPathName, canonicalCandidate, e);
            }
        }

        String savedName = armedPathName;
        loadedPathName = savedName;
        loadedPath = path;
        playbackTimeline.reset(path.durationMs());
        state = State.IDLE;
        armedPathName = null;
        recordingTargets = null;
        recordedWaypoints.clear();
        resetRecordingClock();
        recordingHudTicks = 0;
        clearError();

        LOGGER.info("Camera '{}' saved with {} waypoints and duration {} ms to {}{}",
                savedName,
                path.waypoints().size(),
                path.durationMs(),
                runtimeFile,
                canonicalFile == null ? "" : " 和 " + canonicalFile);
        String savedLocations = runtimeFile
                + (canonicalFile == null ? "" : " 和 " + canonicalFile);
        return "已保存相机路径“" + savedName + "”（" + path.waypoints().size()
                + " 个路径点，" + formatSeconds(path.durationMs()) + " 秒），位置："
                + savedLocations + (canonicalWarning == null ? "" : canonicalWarning);
    }

    /** 处理录制准备后单独按下 R 键的操作。 */
    public String toggleRecording() {
        return switch (state) {
            case ARMED -> startRecording();
            case RECORDING -> saveRecording();
            default -> fail("请先运行 /rtx camera record <名称> 准备录制。");
        };
    }

    /** 取消录制准备或放弃当前录制，不保存。 */
    public String cancelRecording() {
        if (state == State.ARMED) {
            String name = armedPathName;
            armedPathName = null;
            state = State.IDLE;
            clearError();
            return "已取消相机路径“" + name + "”的录制准备。";
        }
        if (state != State.RECORDING) {
            return fail("当前没有准备录制或正在录制的相机路径。");
        }

        String name = armedPathName;
        armedPathName = null;
        recordedWaypoints.clear();
        recordingTargets = null;
        resetRecordingClock();
        recordingHudTicks = 0;
        state = State.IDLE;
        clearError();
        LOGGER.info("Camera recording '{}' cancelled", name);
        return "已取消录制，未保存相机路径“" + name + "”。";
    }

    public boolean shouldHandleRecordingShortcut() {
        return state == State.ARMED || state == State.RECORDING;
    }

    public boolean isRecording() {
        return state == State.RECORDING;
    }

    /** 从头开始按时间回放指定路径。 */
    public String play(String name) {
        return play(name, CameraPlaybackMode.TIME);
    }

    /** 从头开始按指定模式交互回放路径。 */
    public String play(String name, CameraPlaybackMode mode) {
        if (state == State.ARMED || state == State.RECORDING) {
            return fail("请先取消相机录制或录制准备，再开始回放。");
        }
        CameraPlaybackMode selectedMode = Objects.requireNonNull(mode, "mode");
        if (!loadNamedPath(name, Minecraft.getInstance())) {
            return lastError;
        }

        Minecraft client = Minecraft.getInstance();
        playbackTimeline.start(selectedMode, 0L);
        playbackLastNanos = nowNanos();
        // 首次有效渲染时再设定计时起点，确保显示零时刻画面，并排除命令到渲染之间的延迟。
        state = State.PLAYING;
        if (hasPlayerAndWorld(client)) {
            applyLoadedPath(client, 0L);
        }
        clearError();
        LOGGER.info("Camera playback '{}' started ({} ms, clock {})",
                loadedPathName, durationMs(), playbackTimeline.mode().commandName());
        return "正在回放相机路径“" + loadedPathName + "”（" + formatSeconds(durationMs())
                + " 秒），计时模式：" + playbackTimeline.mode().commandName() + "。";
    }

    public String pause() {
        if (state != State.PLAYING) {
            return fail(state == State.PAUSED
                    ? "相机回放已暂停。"
                    : "当前没有正在回放的相机路径。");
        }

        Minecraft client = Minecraft.getInstance();
        long now = nowNanos();
        if (hasPlayerAndWorld(client)) {
            applyLoadedPath(client, positionMs());
        }
        playbackTimeline.reanchor(false);
        playbackLastNanos = now;
        state = State.PAUSED;
        clearError();
        return "已暂停回放“" + loadedPathName + "”，位置：" + formatSeconds(positionMs())
                + " 秒（" + playbackTimeline.mode().commandName() + "）。";
    }

    public String resume() {
        if (state != State.PAUSED) {
            return fail(state == State.PLAYING
                    ? "正在回放相机路径。"
                    : "当前没有可恢复的相机回放。");
        }

        Minecraft client = Minecraft.getInstance();
        playbackTimeline.reanchor(true);
        playbackLastNanos = nowNanos();
        state = State.PLAYING;
        if (hasPlayerAndWorld(client)) {
            applyLoadedPath(client, positionMs());
        }
        clearError();
        return "已恢复回放“" + loadedPathName + "”，位置：" + formatSeconds(positionMs())
                + " 秒（" + playbackTimeline.mode().commandName() + "）。";
    }

    /**
     * 按毫秒跳转到已加载路径上的指定时刻。回放或暂停状态保持不变，跳到终点时结束。
     * 路径处于空闲状态时只应用一次相机姿态。
     */
    public String seek(long timeMs) {
        if (state == State.ARMED || state == State.RECORDING) {
            return fail("请先取消相机录制或录制准备，再跳转到指定位置。");
        }
        if (loadedPath == null) {
            return fail("尚未加载相机路径，请先指定名称。");
        }

        long clampedTimeMs = clamp(timeMs, 0L, durationMs());
        playbackTimeline.reset(clampedTimeMs);
        playbackLastNanos = nowNanos();

        Minecraft client = Minecraft.getInstance();
        if (hasPlayerAndWorld(client)) {
            applyLoadedPath(client, clampedTimeMs);
        }
        state = stateAfterSeek(state, clampedTimeMs, durationMs());
        clearError();
        return "相机路径“" + loadedPathName + "”已跳转至 " + formatSeconds(clampedTimeMs)
                + " / " + formatSeconds(durationMs()) + " 秒。";
    }

    /** 加载指定路径并跳转到目标时刻，不启动回放。 */
    public String seek(String name, long timeMs) {
        if (state == State.ARMED || state == State.RECORDING) {
            return fail("请先取消相机录制或录制准备，再跳转到指定位置。");
        }
        if (!loadForBenchmark(name)) {
            return lastError;
        }
        return seek(timeMs);
    }

    /** 停止回放，或取消正在准备或进行中的录制。 */
    public String stop() {
        return switch (state) {
            case ARMED, RECORDING -> cancelRecording();
            case PLAYING, PAUSED -> {
                String name = loadedPathName;
                state = State.IDLE;
                playbackTimeline.reanchor(true);
                clearError();
                LOGGER.info("Camera playback '{}' stopped at {} ms", name, positionMs());
                yield "已停止回放“" + name + "”，位置：" + formatSeconds(positionMs()) + " 秒。";
            }
            case IDLE -> {
                clearError();
                yield "相机已处于空闲状态。";
            }
        };
    }

    public String status() {
        return switch (state) {
            case IDLE -> loadedPath == null
                    ? "相机：空闲"
                    : "相机：空闲 | 已加载“" + loadedPathName + "” | "
                            + formatSeconds(positionMs()) + " / " + formatSeconds(durationMs()) + " 秒";
            case ARMED -> "相机：准备录制“" + armedPathName + "” | 按 R 录制";
            case RECORDING -> "相机：正在录制“" + armedPathName + "” | "
                    + formatSeconds(recordingElapsedMs()) + " 秒 | "
                    + recordedWaypoints.size() + " 个路径点 | 按 R 保存";
            case PLAYING -> "相机：正在回放“" + loadedPathName + "” | "
                    + formatSeconds(positionMs()) + " / " + formatSeconds(durationMs()) + " 秒"
                    + playbackClockStatus();
            case PAUSED -> "相机：已暂停“" + loadedPathName + "” | "
                    + formatSeconds(positionMs()) + " / " + formatSeconds(durationMs()) + " 秒"
                    + playbackClockStatus();
        };
    }

    /** 加载基准测试的相机路径，并将交互回放位置归零，不启动回放。 */
    public boolean loadForBenchmark(String name) {
        if (state == State.ARMED || state == State.RECORDING) {
            fail("相机正在录制或准备录制，无法加载基准测试路径。");
            return false;
        }
        if (!loadNamedPath(name, Minecraft.getInstance())) {
            return false;
        }

        state = State.IDLE;
        playbackTimeline.reset(0L);
        clearError();
        return true;
    }

    /** 应用外部基准测试时钟指定的时间，不改变交互回放的时间线或诊断数据。 */
    public boolean applyBenchmarkTime(long timeMs) {
        if (loadedPath == null) {
            fail("尚未加载基准测试的相机路径。");
            return false;
        }

        Minecraft client = Minecraft.getInstance();
        if (!hasPlayerAndWorld(client)) {
            fail("玩家或世界尚未加载，无法应用基准测试的相机时间。");
            return false;
        }

        long clampedTimeMs = clamp(timeMs, 0L, durationMs());
        applyLoadedPath(client, clampedTimeMs);
        clearError();
        return true;
    }

    public boolean holdBenchmarkStart() {
        return applyBenchmarkTime(0L);
    }

    /** 返回固定步长回放和基准测试共用的 60 Hz 路径时间。 */
    public static long fixed60TimeMs(long frameIndex) {
        return FixedStepClock.timeMsForFrame(frameIndex);
    }

    public long durationMs() {
        return loadedPath == null ? 0L : loadedPath.durationMs();
    }

    public String setTimeOfDay(long timeOfDay) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) {
            return fail("尚未加载世界。");
        }

        long normalized = normalizeTimeOfDay(timeOfDay);
        applyTimeOfDay(client, normalized);
        clearError();
        return "已将世界时间设为 " + normalized + "。";
    }

    public Long adjustTimeOfDay(long deltaTicks) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) {
            fail("尚未加载世界。");
            return null;
        }

        long normalized = normalizeTimeOfDay(client.level.getDayTime() + deltaTicks);
        applyTimeOfDay(client, normalized);
        clearError();
        return normalized;
    }

    // 静态镜头

    /**
     * 将玩家当前姿态记入指定镜头集并立即写入文件。因文件系统不区分大小写，
     * 同名镜头会被替换。标记独立于录制和回放，直接采用聊天栏打开时的姿态。
     * @param scene 由调用方读取、路径点无法表示的场景状态
     * @return 给玩家的操作结果
     */
    public String markStillShot(String setName, String shotName, StillShotScene scene) {
        Minecraft client = Minecraft.getInstance();
        if (!hasPlayerAndWorld(client)) {
            return fail("尚未加载世界。");
        }
        String set = normalizeCameraName(setName);
        String name = normalizeCameraName(shotName);
        if (set == null || name == null) {
            return lastError;
        }
        List<StillShot> shots = readStillShots(client, set);
        if (shots == null) {
            return lastError;
        }
        LocalPlayer player = client.player;
        StillShot shot = new StillShot(
                name, player.getX(), player.getY(), player.getZ(),
                Mth.wrapDegrees(player.getYRot()), player.getXRot(),
                normalizeTimeOfDay(client.level.getDayTime()),
                scene.weather(), scene.rtxEnabled(), scene.proceduralClouds());
        boolean replaced = shots.removeIf(existing -> existing.name().equalsIgnoreCase(name));
        shots.add(shot);
        String written = writeStillShots(client, set, shots);
        if (written == null) {
            return lastError;
        }
        clearError();
        return (replaced ? "已替换" : "已标记") + "镜头“" + name + "”（镜头集“" + set + "”共 "
                + shots.size() + " 个镜头），位置：" + formatPose(shot) + "。已保存到 " + written;
    }

    /** 删除指定镜头并保存镜头集。 */
    public String removeStillShot(String setName, String shotName) {
        Minecraft client = Minecraft.getInstance();
        if (!hasPlayerAndWorld(client)) {
            return fail("尚未加载世界。");
        }
        String set = normalizeCameraName(setName);
        String name = normalizeCameraName(shotName);
        if (set == null || name == null) {
            return lastError;
        }
        List<StillShot> shots = readStillShots(client, set);
        if (shots == null) {
            return lastError;
        }
        if (!shots.removeIf(existing -> existing.name().equalsIgnoreCase(name))) {
            return fail("镜头集“" + set + "”中没有镜头“" + name + "”。");
        }
        String written = writeStillShots(client, set, shots);
        if (written == null) {
            return lastError;
        }
        clearError();
        return "已删除镜头“" + name + "”，镜头集“" + set + "”还剩 " + shots.size() + " 个镜头。";
    }

    /** 逐行列出指定镜头集中的镜头，读取失败时说明原因。 */
    public String describeStillShots(String setName) {
        Minecraft client = Minecraft.getInstance();
        if (!hasPlayerAndWorld(client)) {
            return fail("尚未加载世界。");
        }
        String set = normalizeCameraName(setName);
        if (set == null) {
            return lastError;
        }
        List<StillShot> shots = readStillShots(client, set);
        if (shots == null) {
            return lastError;
        }
        clearError();
        if (shots.isEmpty()) {
            return "镜头集“" + set + "”为空，请用 /rtx shot mark <名称> 标记一个镜头。";
        }
        StringBuilder out = new StringBuilder("镜头集“" + set + "”共 " + shots.size() + " 个镜头");
        for (StillShot shot : shots) {
            out.append('\n').append("  ").append(shot.name()).append(": ").append(formatPose(shot))
                    .append("，时间 ").append(shot.timeOfDay())
                    .append("，").append(switch (shot.weather()) {
                        case CLEAR -> "晴天";
                        case RAIN -> "雨天";
                        case THUNDER -> "雷暴";
                    })
                    .append(shot.rtxEnabled() ? "，RTX 开启" : "，RTX 关闭")
                    .append(shot.proceduralClouds() ? "，程序生成云" : "");
        }
        return out.toString();
    }

    /**
     * 加载待拍摄的镜头集。文件不存在或镜头集为空时视为失败，返回 {@code null}
     * 并通过 {@link #lastError()} 提供错误信息。
     */
    public List<StillShot> loadStillShots(String setName) {
        Minecraft client = Minecraft.getInstance();
        String set = normalizeCameraName(setName);
        if (set == null) {
            return null;
        }
        List<StillShot> shots = readStillShots(client, set);
        if (shots == null) {
            return null;
        }
        if (shots.isEmpty()) {
            fail("镜头集“" + set + "”为空或文件不存在：" + stillShotFile(storageTargets(client), set));
            return null;
        }
        clearError();
        return shots;
    }

    /** 每帧应用静态镜头的姿态和时间，避免等待场景稳定时重力和昼夜变化导致画面偏移。 */
    public void holdStillShot(Minecraft client, StillShot shot) {
        if (!hasPlayerAndWorld(client)) {
            return;
        }
        LocalPlayer player = client.player;
        player.moveTo(shot.x(), shot.y(), shot.z(), shot.yaw(), shot.pitch());
        player.setDeltaMovement(0.0, 0.0, 0.0);
        applyTimeOfDay(client, shot.timeOfDay());
    }

    /**
     * 将服务端玩家移动到镜头位置，以便内置服务器加载和发送周围区块。
     * 仅固定客户端的位置无法改变服务器的区块筛选范围。
     */
    public void teleportToStillShot(Minecraft client, StillShot shot) {
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null || client.player == null) {
            return;
        }
        UUID uuid = client.player.getUUID();
        server.execute(() -> {
            ServerPlayer serverPlayer = server.getPlayerList().getPlayer(uuid);
            if (serverPlayer == null) {
                return;
            }
            serverPlayer.teleportTo(serverPlayer.serverLevel(),
                    shot.x(), shot.y(), shot.z(), java.util.Set.of(), shot.yaw(), shot.pitch(), false);
            serverPlayer.setDeltaMovement(0.0, 0.0, 0.0);
        });
    }

    private List<StillShot> readStillShots(Minecraft client, String set) {
        StorageTargets targets = storageTargets(client);
        Path runtimeFile = stillShotFile(targets, set);
        Path managedFile = managedStillShotFile(targets, set);
        // 与相机路径采用相同优先级，使用运行时和托管副本中较新的一份，避免重新暂存前遗漏新标记。
        Path source = runtimeFile;
        if (managedFile != null && Files.isRegularFile(managedFile)
                && (!Files.isRegularFile(runtimeFile) || isNewer(managedFile, runtimeFile))) {
            source = managedFile;
        }
        if (!Files.isRegularFile(source)) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(StillShotCodec.parse(Files.readString(source, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Failed to read shot set '{}' from {}", set, source, e);
            fail("读取镜头集“" + set + "”失败，路径：" + source + "，" + safeExceptionMessage(e));
            return null;
        }
    }

    /** 写入运行时镜头集，有托管目录时再写入其副本，返回保存位置。 */
    private String writeStillShots(Minecraft client, String set, List<StillShot> shots) {
        StorageTargets targets = storageTargets(client);
        String json = StillShotCodec.toJson(shots);
        Path runtimeFile = stillShotFile(targets, set);
        try {
            writeAtomically(runtimeFile, json);
        } catch (IOException e) {
            LOGGER.warn("Failed to save shot set '{}' to {}", set, runtimeFile, e);
            fail("保存镜头集“" + set + "”失败，路径：" + runtimeFile + "，" + safeExceptionMessage(e));
            return null;
        }
        Path managedFile = managedStillShotFile(targets, set);
        if (managedFile == null || !Files.isDirectory(managedFile.getParent().getParent())) {
            return runtimeFile.toString();
        }
        try {
            writeAtomically(managedFile, json);
            return runtimeFile + " 和 " + managedFile;
        } catch (IOException e) {
            LOGGER.warn("Saved runtime shot set '{}', but failed to update {}", set, managedFile, e);
            return runtimeFile + "（写入测试资源目录失败：" + safeExceptionMessage(e) + "）";
        }
    }

    private static Path managedStillShotFile(StorageTargets targets, String set) {
        return targets.shotDirectory() == null ? null : targets.shotDirectory().resolve(set + STILL_SHOT_SUFFIX);
    }

    private static Path stillShotFile(StorageTargets targets, String set) {
        return targets.runtimeDirectory().resolve(set + STILL_SHOT_SUFFIX);
    }

    private static String formatPose(StillShot shot) {
        return String.format(Locale.ROOT, "%.1f %.1f %.1f 偏航 %.1f 俯仰 %.1f",
                shot.x(), shot.y(), shot.z(), shot.yaw(), shot.pitch());
    }

    /** 由命令读取镜头姿态之外的场景状态，避免相机模块依赖渲染器状态。 */
    public record StillShotScene(StillShot.Weather weather, boolean rtxEnabled, boolean proceduralClouds) {}

    public State state() {
        return state;
    }

    public String loadedPathName() {
        return loadedPathName;
    }

    CameraPath loadedPath() {
        return loadedPath;
    }

    public long positionMs() {
        if (loadedPath == null) {
            return 0L;
        }
        return playbackTimeline.positionMs(durationMs());
    }

    public String lastError() {
        return lastError;
    }

    private boolean loadNamedPath(String name, Minecraft client) {
        String normalizedName = normalizeCameraName(name);
        if (normalizedName == null) {
            return false;
        }

        StorageTargets targets = storageTargets(client);
        Path canonicalFile = targets.canonicalDirectory() == null
                ? null
                : targets.canonicalDirectory().resolve(normalizedName + ".json");
        Path runtimeFile = targets.runtimeDirectory().resolve(normalizedName + ".json");

        Path fixtureFile = targets.runtimeDirectory()
                .resolve(FIXTURE_SUBDIRECTORY)
                .resolve(normalizedName + ".json");
        List<Path> candidates = new ArrayList<>();
        boolean runtimeFirst = canonicalFile != null
                && Files.isRegularFile(runtimeFile)
                && Files.isRegularFile(canonicalFile)
                && isNewer(runtimeFile, canonicalFile);
        if (runtimeFirst) {
            candidates.add(runtimeFile);
        }
        if (canonicalFile != null) {
            candidates.add(canonicalFile);
        }
        if (!runtimeFirst) {
            candidates.add(runtimeFile);
        }
        candidates.add(fixtureFile);

        List<String> failures = new ArrayList<>();
        boolean foundCandidate = false;
        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            foundCandidate = true;
            try {
                String json = Files.readString(candidate, StandardCharsets.UTF_8);
                CameraPath path = CameraPathCodec.parse(json);
                loadedPathName = normalizedName;
                loadedPath = path;
                playbackTimeline.reset(0L);
                clearError();
                LOGGER.info("Loaded camera '{}' from {} ({} waypoints, {} ms)",
                        normalizedName, candidate, path.waypoints().size(), path.durationMs());
                return true;
            } catch (IOException | RuntimeException e) {
                String failure = candidate + ": " + safeExceptionMessage(e);
                failures.add(failure);
                LOGGER.warn("Failed to load camera '{}' from {}; trying the next source",
                        normalizedName, candidate, e);
            }
        }

        if (!foundCandidate) {
            fail("以下位置均未找到相机路径“" + normalizedName + "”："
                    + String.join(", ", candidates.stream().map(Path::toString).toList()) + ".");
        } else {
            fail("所有来源均无法加载相机路径“" + normalizedName + "”："
                    + String.join("; ", failures));
        }
        return false;
    }

    private static boolean isNewer(Path candidate, Path reference) {
        try {
            return Files.getLastModifiedTime(candidate).compareTo(Files.getLastModifiedTime(reference)) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    private StorageTargets storageTargets(Minecraft client) {
        Minecraft resolvedClient = client != null ? client : Minecraft.getInstance();
        Path runDirectory = resolvedClient.gameDirectory.toPath().toAbsolutePath().normalize();
        String worldKey = managedTarget == null
                ? deriveWorldKey(resolvedClient)
                : managedTarget.storageKey();
        Path runtimeDirectory = runDirectory.resolve("camera-paths").resolve(worldKey);

        if (managedTarget == null) {
            return new StorageTargets(runtimeDirectory, null, null);
        }
        return new StorageTargets(
                runtimeDirectory, managedTarget.canonicalDirectory(), managedTarget.shotDirectory());
    }

    private void unloadPlayback() {
        if (state == State.PLAYING || state == State.PAUSED) {
            state = State.IDLE;
        }
        loadedPathName = null;
        loadedPath = null;
        playbackTimeline.resetToDefault(0L);
        playbackLastNanos = 0L;
    }

    private void advanceRecordingClock(long now) {
        if (!recordingClockActive) {
            recordingLastNanos = now;
            recordingClockActive = true;
            return;
        }
        recordingElapsedNanos = saturatingAdd(
                recordingElapsedNanos,
                monotonicDelta(now, recordingLastNanos)
        );
        recordingLastNanos = now;
    }

    private void suspendRecordingClock(long now) {
        recordingLastNanos = now;
        recordingClockActive = false;
    }

    private void suspendPlaybackClock(long now) {
        playbackTimeline.reanchor(true);
        playbackLastNanos = now;
    }

    private void resetRecordingClock() {
        recordingElapsedNanos = 0L;
        recordingLastNanos = 0L;
        recordingClockActive = false;
    }

    private long recordingElapsedMs() {
        return recordingElapsedNanos / NANOS_PER_MILLISECOND;
    }

    private String playbackClockStatus() {
        return formatPlaybackClockStatus(
                playbackTimeline.mode(),
                playbackTimeline.lastRawFrameNanos(),
                playbackTimeline.lastAdvanceNanos(),
                playbackTimeline.smoothingLagNanos()
        );
    }

    static String formatPlaybackClockStatus(
            CameraPlaybackMode mode,
            long rawFrameNanos,
            long cameraAdvanceNanos,
            long smoothingLagNanos
    ) {
        String status = " | 计时模式 " + mode.commandName()
                + " | 原始帧耗时 " + formatMilliseconds(Math.max(0L, rawFrameNanos)) + "ms"
                + " | 相机推进 "
                + formatMilliseconds(Math.max(0L, cameraAdvanceNanos)) + "ms";
        if (mode == CameraPlaybackMode.TIME && smoothingLagNanos > 0L) {
            long lagMs = Math.max(
                    1L,
                    Math.round(smoothingLagNanos / (double) NANOS_PER_MILLISECOND)
            );
            status += " | 平滑延迟 " + formatSeconds(lagMs) + "s";
        }
        return status;
    }

    static State stateAfterSeek(State currentState, long positionMs, long durationMs) {
        if ((currentState == State.PLAYING || currentState == State.PAUSED)
                && positionMs >= durationMs) {
            return State.IDLE;
        }
        return currentState;
    }

    private void captureExactFinalWaypoint(Minecraft client) {
        long elapsedMs = recordingElapsedMs();
        storeRecordingWaypoint(
                recordedWaypoints,
                captureWaypoint(client.player, elapsedMs, client)
        );
    }

    /**
     * 合并渲染卡顿后连续补算的客户端刻。相邻采样的实际时间可能只差几毫秒，
     * 但每个客户端刻都会更新玩家位置。保留最后的控制点可以避免极短的高速移动，
     * 同时维持录制的原始时长与最终姿态。
     */
    static void storeRecordingWaypoint(
            List<CameraPath.Waypoint> waypoints,
            CameraPath.Waypoint waypoint
    ) {
        if (waypoints.isEmpty()) {
            waypoints.add(waypoint);
            return;
        }

        int lastIndex = waypoints.size() - 1;
        CameraPath.Waypoint previous = waypoints.get(lastIndex);
        if (waypoint.timeMs() < previous.timeMs()) {
            throw new IllegalArgumentException("录制路径点的时间不能倒退");
        }
        if (waypoint.timeMs() == previous.timeMs()) {
            waypoints.set(lastIndex, waypoint);
            return;
        }

        long intervalMs = waypoint.timeMs() - previous.timeMs();
        if (waypoints.size() > 1 && intervalMs < MIN_RECORDING_WAYPOINT_INTERVAL_MS) {
            waypoints.set(lastIndex, waypoint);
            return;
        }
        if (waypoints.size() == 1 && intervalMs < MIN_RECORDING_WAYPOINT_INTERVAL_MS) {
            return;
        }
        waypoints.add(waypoint);
    }

    private static CameraPath.Waypoint captureWaypoint(
            LocalPlayer player,
            long timeMs,
            Minecraft client
    ) {
        Long timeOfDay = client.level == null
                ? null
                : normalizeTimeOfDay(client.level.getDayTime());
        return new CameraPath.Waypoint(
                timeMs,
                player.getX(),
                player.getY(),
                player.getZ(),
                player.getYRot(),
                player.getXRot(),
                timeOfDay
        );
    }

    private void applyLoadedPath(Minecraft client, long timeMs) {
        CameraPath.Sample sample = loadedPath.sampleAt(timeMs);
        LocalPlayer player = client.player;
        // 回放姿态已经插值。保持玩家前后两帧变换一致，避免相机再按 20 Hz 的客户端刻历史插值。
        player.moveTo(
                sample.x(),
                sample.y(),
                sample.z(),
                sample.yaw(),
                sample.pitch()
        );
        player.setDeltaMovement(0.0, 0.0, 0.0);
        if (sample.timeOfDay() != null) {
            applyTimeOfDay(client, sample.timeOfDay());
        }
    }

    private static void applyTimeOfDay(Minecraft client, long timeOfDay) {
        long normalized = normalizeTimeOfDay(timeOfDay);
        if (client.level != null) {
            client.level.getLevelData().setDayTime(normalized);
        }

        MinecraftServer server = client.getSingleplayerServer();
        if (server != null) {
            for (ServerLevel world : server.getAllLevels()) {
                world.setDayTime(normalized);
            }
        }
    }

    private static long normalizeTimeOfDay(long timeOfDay) {
        return Math.floorMod(timeOfDay, MINECRAFT_DAY_TICKS);
    }

    private static boolean isActive(Minecraft client) {
        return hasPlayerAndWorld(client) && !isPausedOrWillPause(client);
    }

    private static boolean hasPlayerAndWorld(Minecraft client) {
        return client != null && client.player != null && client.level != null;
    }

    /**
     * 同时检查本次渲染刚打开的暂停界面和覆盖层。{@link Minecraft#isPaused()} 的缓存
     * 要到渲染结束才更新，仅检查缓存会在暂停菜单出现后多推进一帧。
     */
    private static boolean isPausedOrWillPause(Minecraft client) {
        MinecraftServer server = client.getSingleplayerServer();
        boolean screenPauses = client.screen != null && client.screen.isPauseScreen();
        boolean overlayPauses = client.getOverlay() != null && client.getOverlay().isPauseScreen();
        return isPausedOrWillPause(
                client.isPaused(),
                client.hasSingleplayerServer(),
                server != null && server.isPublished(),
                screenPauses,
                overlayPauses
        );
    }

    static boolean isPausedOrWillPause(
            boolean cachedPaused,
            boolean integratedServerRunning,
            boolean serverRemote,
            boolean screenPauses,
            boolean overlayPauses
    ) {
        return cachedPaused
                || integratedServerRunning
                && !serverRemote
                && (screenPauses || overlayPauses);
    }

    private static void writeAtomically(Path file, String json) throws IOException {
        Path directory = file.getParent();
        Files.createDirectories(directory);
        Path temporaryFile = Files.createTempFile(directory, file.getFileName().toString() + ".", ".tmp");
        boolean moved = false;
        try {
            Files.writeString(temporaryFile, json, StandardCharsets.UTF_8);
            try {
                Files.move(
                        temporaryFile,
                        file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporaryFile, file, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporaryFile);
            }
        }
    }

    private String normalizeCameraName(String name) {
        if (name == null || name.isBlank()) {
            fail("相机路径名不能为空。");
            return null;
        }
        String normalized = name.trim();
        if (normalized.toLowerCase(Locale.ROOT).endsWith(".json")) {
            normalized = normalized.substring(0, normalized.length() - ".json".length());
        }
        if (!CameraNames.isValid(normalized)) {
            fail("相机路径名“" + name + "”无效。" + CameraNames.RULE);
            return null;
        }
        // 镜头集也保存在相机目录中，保留 .shots 后缀可防止相机路径覆盖镜头集。
        if (normalized.toLowerCase(Locale.ROOT).endsWith(RESERVED_SHOT_SET_NAME_SUFFIX)) {
            fail("相机路径名“" + name + "”无效。后缀“" + RESERVED_SHOT_SET_NAME_SUFFIX
                    + "”为镜头集保留。");
            return null;
        }
        return normalized;
    }

    /** 仅接受单个目录名。允许中文和内部空格，同时拒绝路径分隔符及 Windows 设备名。 */
    public static String requireManagedComponent(String value, String description) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(description + " 不能为空");
        }
        String normalized = value.trim();
        if (normalized.length() > 255 || normalized.startsWith(".") || normalized.endsWith(".")
                || CameraNames.isWindowsReserved(normalized)
                || !normalized.codePoints().allMatch(c -> Character.isLetterOrDigit(c)
                        || c == ' ' || c == '.' || c == '_' || c == '-')) {
            throw new IllegalArgumentException(description + " 必须是安全的单个目录名：" + value);
        }
        return normalized;
    }

    private static String safePathComponent(String value, String fallback) {
        String source = value == null ? "" : value.trim();
        StringBuilder result = new StringBuilder(Math.min(source.length(), 96));
        boolean lastWasReplacement = false;
        for (int i = 0; i < source.length() && result.length() < 96; i++) {
            char c = source.charAt(i);
            boolean safe = c >= 'a' && c <= 'z'
                    || c >= 'A' && c <= 'Z'
                    || c >= '0' && c <= '9'
                    || c == '.'
                    || c == '_'
                    || c == '-';
            if (safe) {
                result.append(c);
                lastWasReplacement = false;
            } else if (!lastWasReplacement) {
                result.append('_');
                lastWasReplacement = true;
            }
        }

        while (!result.isEmpty() && (result.charAt(0) == '.' || result.charAt(0) == ' ')) {
            result.deleteCharAt(0);
        }
        while (!result.isEmpty()) {
            char last = result.charAt(result.length() - 1);
            if (last != '.' && last != ' ') {
                break;
            }
            result.deleteCharAt(result.length() - 1);
        }

        String safe = result.toString();
        if (safe.isBlank() || safe.equals(".") || safe.equals("..")) {
            safe = fallback;
        }
        if (CameraNames.isWindowsReserved(safe)) {
            safe = "_" + safe;
        }
        return safe.isBlank() ? "unknown-world" : safe;
    }

    private long nowNanos() {
        return nanoTimeSource.getAsLong();
    }

    private static long monotonicDelta(long now, long previous) {
        long delta = now - previous;
        return delta > 0L ? delta : 0L;
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0L) {
            return left;
        }
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private static long clamp(long value, long minimum, long maximum) {
        return Math.max(minimum, Math.min(value, maximum));
    }

    private static String formatSeconds(long milliseconds) {
        return String.format(Locale.ROOT, "%.3f", milliseconds / 1_000.0);
    }

    private static String formatMilliseconds(long nanoseconds) {
        return String.format(Locale.ROOT, "%.3f", nanoseconds / 1_000_000.0);
    }

    private static String safeExceptionMessage(Throwable error) {
        if (error instanceof java.nio.file.AccessDeniedException) return "没有访问权限，请检查目录权限或文件占用情况。";
        if (error instanceof java.nio.file.NoSuchFileException) return "文件或目录不存在。";
        if (error instanceof java.nio.charset.CharacterCodingException) return "请将文件保存为 UTF-8 编码。";
        if (error instanceof IOException) return "文件读写失败，请检查路径、权限和可用磁盘空间。";
        String message = error.getMessage();
        return message == null || message.isBlank() ? "操作失败，详情见日志。" : message;
    }

    private String fail(String message) {
        lastError = message;
        return message;
    }

    private void clearError() {
        lastError = "";
    }
}
