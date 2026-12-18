/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 将游戏状态映射为 minecraft-logic 配置图层。每个配置文件对应一个运行时图层，
 * 由渲染线程根据相机更新混合强度和作者设定的阈值，客户端命令也在此线程执行。
 *
 * <p>初始化时从 {@code <gameDir>/rtx-remix/mods/minecraft-logic/confs/} 获取模组的通用配置。
 * 单人世界随存档携带的 {@code <world>/rtx-remix/confs/} 在加入时加载，在离开时释放。
 * 远程服务器不提供本地存档目录。世界层比同名模组层优先级略高，地图可以按选项覆盖，
 * 其余选项仍然继承。获取、加入世界和重新加载时，在这两个目录下按文件名发现
 * {@code biomes/*.conf} 和 {@code zones/*.conf}。固定图层始终来自模组。
 *
 * <p>运行时逐帧解析图层优先级，本类负责随时间平滑过渡。平滑层与目标的差值每半秒减半，
 * 从满强度到零约五秒后差值小于 0.001，此时直接对齐目标。进出水、调整视距和切换时段
 * 必须即时生效。时段有自己的平滑曲线，命令和基准测试跳转时间时无需等待。降雨、雷暴已由
 * 原版在约五秒内渐变。体积光稳定层在天气、群系、区域变化期间及结束后短暂保持满强度。
 * 以上各项都不再叠加平滑。运行时保留上次强度，只在需要发送新值时调用 JNI。
 */
public final class ConfLayerDriver {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConfLayerDriver.class);

    /** 剩余差值每秒减半的次数。 */
    static final float SMOOTHING_FACTOR = 2.0f;
    /** 剩余差异已不可见时，直接抵达目标值。 */
    static final float SNAP_EPSILON = 0.001f;
    /** 过渡期间变化量未超过阈值时跳过 JNI 调用。 */
    static final float SEND_EPSILON = 1.0e-4f;
    /** 限制每帧的时间增量，防止卡顿后平滑值骤变。 */
    private static final float MAX_FRAME_DT_SECONDS = 0.25f;

    // 固定的游戏昼夜时间表。作者只需调整四个端点配置，混合时机由模组统一管理，不属于文件格式。
    static final long DAY_LENGTH_TICKS = 24000L;
    static final long DAWN_TO_DAY_END_TICK = 1000L;
    static final long DAY_TO_DUSK_START_TICK = 11000L;
    static final long DUSK_TICK = 12000L;
    static final long DUSK_TO_NIGHT_END_TICK = 13000L;
    static final long NIGHT_TO_DAWN_START_TICK = 23000L;

    /** 区分配置来自安装目录的通用模板，还是地图存档附带的配置。 */
    enum LayerSource {
        MOD,
        WORLD
    }

    /** 图层目录的一行。逻辑通道名可以由两个来源共用，因此运行时按唯一标识保存图层，按通道查找每帧目标。 */
    static final class LayerSpec {
        private final String name;
        private final String confPath;
        private final float priority;
        private final float blendThreshold;
        private final boolean smoothed;
        private final LayerSource source;

        LayerSpec(
                String name,
                String confPath,
                float priority,
                float blendThreshold,
                boolean smoothed,
                LayerSource source) {
            this.name = name;
            this.confPath = confPath;
            this.priority = priority;
            this.blendThreshold = blendThreshold;
            this.smoothed = smoothed;
            this.source = source;
        }

        String name() { return name; }
        String confPath() { return confPath; }
        float priority() { return priority; }
        float blendThreshold() { return blendThreshold; }
        boolean smoothed() { return smoothed; }
        LayerSource source() { return source; }

        /** 同一通道的不同来源使用不同的唯一标识。 */
        String id() {
            return source == LayerSource.WORLD ? WORLD_ID_PREFIX + name : name;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof LayerSpec)) {
                return false;
            }
            LayerSpec spec = (LayerSpec) other;
            return Float.compare(priority, spec.priority) == 0
                    && Float.compare(blendThreshold, spec.blendThreshold) == 0
                    && smoothed == spec.smoothed
                    && name.equals(spec.name)
                    && confPath.equals(spec.confPath)
                    && source == spec.source;
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, confPath, priority, blendThreshold, smoothed, source);
        }
    }

    /** 在图层索引和状态输出中标明配置来自世界目录。 */
    static final String WORLD_ID_PREFIX = "world/";

    // 自动发现群系和区域配置，每个有效的 .conf 文件对应一层。
    private static final float BIOME_PRIORITY = 6000f;
    private static final float BIOME_BLEND_THRESHOLD = 0.01f;
    private static final float ZONE_PRIORITY = 11000f;
    private static final float ZONE_BLEND_THRESHOLD = 0.01f;
    // 世界配置的优先级仅略高于对应模组配置，使地图只覆盖自己指定的选项。
    private static final float WORLD_BIOME_PRIORITY = 6500f;
    private static final float WORLD_ZONE_PRIORITY = 11500f;

    /**
     * 固定目录由水下、自动视距、体积光稳定、两种天气及四个时段共九层组成。
     * {@code ConfLayerDriverTest} 将每行与随模组提供的配置文件核对。群系和区域按文件名发现。
     *
     * <p>水下优先级最高，区域高于群系，雷暴高于降雨，时段提供环境基础。
     * 自动视距和体积光稳定层排在情境层之后，允许作者在情境配置中覆盖它们。
     * 运行时使用嵌套线性插值，黎明、白天、黄昏、夜晚的优先级必须依次提高，
     * 才能与预设强度曲线匹配。避开运行时默认的动态图层优先级 10000。
     */
    static final List<LayerSpec> STATIC_LAYER_TABLE = buildStaticLayerTable();

    /** 添加新的固定效果须同步更新目录、安装包配置、逐帧目标、平滑策略、优先级、目录行数测试及作者指南。群系和区域则按文件名自动发现。 */
    private static List<LayerSpec> buildStaticLayerTable() {
        List<LayerSpec> table = new ArrayList<>();
        table.add(new LayerSpec(LogicChannels.UNDERWATER, "confs/water.conf", 20000f, 0.5f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.VIEW_DISTANCE,
                "confs/view_distance.conf", 3000f, 0.01f, false, LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.VOLUMETRICS_SETTLING,
                "confs/volumetrics/settling.conf", 3100f, 0.01f, false, LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.WEATHER_THUNDER, "confs/weather/thunder.conf", 5500f, 0.01f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.WEATHER_RAIN, "confs/weather/rain.conf", 5000f, 0.01f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.TIME_DAWN, "confs/time/dawn.conf", 4000f, 0.5f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.TIME_DAY, "confs/time/day.conf", 4001f, 0.5f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.TIME_DUSK, "confs/time/dusk.conf", 4002f, 0.5f, false,
                LayerSource.MOD));
        table.add(new LayerSpec(LogicChannels.TIME_NIGHT, "confs/time/night.conf", 4003f, 0.5f, false,
                LayerSource.MOD));
        return Collections.unmodifiableList(
                new ArrayList<LayerSpec>(table));
    }

    /** 四个固定时段配置在运行时使用的强度。 */
    static final class TimeLayerStrengths {
        private static final TimeLayerStrengths ZERO = new TimeLayerStrengths(0.0f, 0.0f, 0.0f, 0.0f);

        private final float dawn;
        private final float day;
        private final float dusk;
        private final float night;

        TimeLayerStrengths(float dawn, float day, float dusk, float night) {
            this.dawn = dawn;
            this.day = day;
            this.dusk = dusk;
            this.night = night;
        }

        float dawn() { return dawn; }
        float day() { return day; }
        float dusk() { return dusk; }
        float night() { return night; }

        @Override
        public boolean equals(Object object) {
            if (this == object) return true;
            if (!(object instanceof TimeLayerStrengths)) return false;
            TimeLayerStrengths other = (TimeLayerStrengths) object;
            return Float.compare(dawn, other.dawn) == 0
                    && Float.compare(day, other.day) == 0
                    && Float.compare(dusk, other.dusk) == 0
                    && Float.compare(night, other.night) == 0;
        }

        @Override
        public int hashCode() {
            int result = Float.floatToIntBits(dawn);
            result = 31 * result + Float.floatToIntBits(day);
            result = 31 * result + Float.floatToIntBits(dusk);
            result = 31 * result + Float.floatToIntBits(night);
            return result;
        }
    }

    /** 将循环世界时间映射到四个时段。稳定时保持一层满权重，过渡时按平滑曲线混合相邻两层。夜晚层优先级最高，因此夜转晨时保持黎明层满权重并逐步降低夜晚层，才能在嵌套插值中正确过渡。 */
    static TimeLayerStrengths timeLayerStrengths(long timeOfDay) {
        long tick = Math.floorMod(timeOfDay, DAY_LENGTH_TICKS);
        if (tick < DAWN_TO_DAY_END_TICK) {
            float day = transitionStrength(tick, 0L, DAWN_TO_DAY_END_TICK);
            return new TimeLayerStrengths(1.0f, day, 0.0f, 0.0f);
        }
        if (tick < DAY_TO_DUSK_START_TICK) {
            return new TimeLayerStrengths(0.0f, 1.0f, 0.0f, 0.0f);
        }
        if (tick < DUSK_TICK) {
            float dusk = transitionStrength(tick, DAY_TO_DUSK_START_TICK, DUSK_TICK);
            return new TimeLayerStrengths(0.0f, 1.0f, dusk, 0.0f);
        }
        if (tick < DUSK_TO_NIGHT_END_TICK) {
            float night = transitionStrength(tick, DUSK_TICK, DUSK_TO_NIGHT_END_TICK);
            return new TimeLayerStrengths(0.0f, 0.0f, 1.0f, night);
        }
        if (tick < NIGHT_TO_DAWN_START_TICK) {
            return new TimeLayerStrengths(0.0f, 0.0f, 0.0f, 1.0f);
        }
        float transition = transitionStrength(tick, NIGHT_TO_DAWN_START_TICK, DAY_LENGTH_TICKS);
        return new TimeLayerStrengths(1.0f, 0.0f, 0.0f, 1.0f - transition);
    }

    private static float transitionStrength(long tick, long start, long end) {
        float linear = (float) (tick - start) / (float) (end - start);
        return linear * linear * (3.0f - 2.0f * linear);
    }

    /** 将群系配置文件主名映射到图层。文件名不含命名空间，仅接受当前游戏版本的原版群系路径。 */
    static List<LayerSpec> biomeRowsFromStems(
            List<String> stems,
            LayerSource source,
            Set<String> vanillaBiomes) {
        List<String> sorted = new ArrayList<>(stems);
        sorted.sort(String::compareTo);
        List<LayerSpec> rows = new ArrayList<>();
        float priority = source == LayerSource.WORLD ? WORLD_BIOME_PRIORITY : BIOME_PRIORITY;
        for (String stem : sorted) {
            if (!vanillaBiomes.contains(stem)) {
                LOGGER.warn("Ignoring biome conf with unknown filename stem '{}' in confs/biomes/ "
                        + "(use an exact vanilla 1.21.1 biome path)", stem);
                continue;
            }
            rows.add(new LayerSpec(LogicChannels.BIOME_PREFIX + stem,
                    "confs/biomes/" + stem + ".conf",
                    priority, BIOME_BLEND_THRESHOLD, true, source));
        }
        return rows;
    }

    /** 区域的文件主名决定 mc.zone 通道后缀，所有有效区域配置共享区域优先级。 */
    static List<LayerSpec> zoneRowsFromStems(List<String> stems, LayerSource source) {
        List<String> sorted = new ArrayList<>(stems);
        sorted.sort(String::compareTo);
        List<LayerSpec> rows = new ArrayList<>();
        float priority = source == LayerSource.WORLD ? WORLD_ZONE_PRIORITY : ZONE_PRIORITY;
        for (String stem : sorted) {
            if (!isValidZoneStem(stem)) {
                LOGGER.warn("Ignoring zone conf with invalid zone name '{}' in confs/zones/ "
                        + "(zone names are single non-flag tokens)", stem);
                continue;
            }
            rows.add(new LayerSpec(LogicChannels.ZONE_PREFIX + stem, "confs/zones/" + stem + ".conf",
                    priority, ZONE_BLEND_THRESHOLD, true, source));
        }
        return rows;
    }

    /** 沿用区域解析器的名称约束，必须是非空、不含空白且不以参数标记开头的单个名称。 */
    static boolean isValidZoneStem(String stem) {
        return !stem.isEmpty() && !stem.startsWith("--")
                && stem.chars().noneMatch(Character::isWhitespace);
    }

    private static final class LayerState {
        final LayerSpec spec;
        long handle;
        float target;
        float current;
        float lastSent;
        boolean sendFailureLogged;
        /** 空配置不影响画面，因此其平滑过程无须影响体积光历史。 */
        boolean inert;

        LayerState(LayerSpec spec) {
            this.spec = spec;
        }
    }

    /** 体积光辐亮度缓存跨帧累积。介质变化时保持满强度以缩短历史，最后一次变化后继续保持 HOLD_SECONDS 秒，等雾和光束收敛到新介质后再恢复长历史。 */
    static final class SettlingEnvelope {
        static final float HOLD_SECONDS = 0.75f;
        private float holdSeconds;

        /** 推进一帧，保持阶段返回 1，完全释放后返回 0。 */
        float advance(boolean transitioning, float dtSeconds) {
            holdSeconds = transitioning ? HOLD_SECONDS : Math.max(0.0f, holdSeconds - dtSeconds);
            return holdSeconds > 0.0f ? 1.0f : 0.0f;
        }
    }

    /** 隔离配置层的原生调用，以便在不加载 JNI 时测试生命周期。 */
    interface ConfigLayerApi {
        long acquireConfigLayer(String path, float priority, float blendThreshold);

        void setConfigLayerBlending(long handle, float strength, float blendThreshold);

        void releaseConfigLayer(long handle);
    }

    private static final class RemixConfigLayerApi implements ConfigLayerApi {
        private final RemixAPI delegate;

        private RemixConfigLayerApi(RemixAPI delegate) {
            this.delegate = delegate;
        }

        @Override
        public long acquireConfigLayer(String path, float priority, float blendThreshold) {
            return delegate.acquireConfigLayer(path, priority, blendThreshold);
        }

        @Override
        public void setConfigLayerBlending(long handle, float strength, float blendThreshold) {
            delegate.setConfigLayerBlending(handle, strength, blendThreshold);
        }

        @Override
        public void releaseConfigLayer(long handle) {
            delegate.releaseConfigLayer(handle);
        }
    }

    // 按图层唯一标识索引，使模组层与世界层能同时驱动同一通道。逐帧目标通过通道索引查找。
    private final Map<String, LayerState> layersById = new LinkedHashMap<>();
    private final Map<String, List<LayerState>> channelIndex = new HashMap<>();
    // 仅在目录变化时按前缀重新分类，避免在逐帧更新中重复扫描。
    private List<LayerState> zoneLayers = Collections.emptyList();
    private List<LayerState> biomeLayers = Collections.emptyList();
    private ConfigLayerApi configLayerApi;
    private Path gameDir;
    /** 加入单人世界时指向存档内的 rtx-remix 目录，否则为空。 */
    private Path worldConfRoot;
    private boolean active = false;
    private long lastFrameNanos = 0;
    private final SettlingEnvelope settling = new SettlingEnvelope();
    private float lastRainGradient;
    private float lastThunderGradient;
    private final Set<String> vanillaBiomeNames;

    public ConfLayerDriver() {
        this(Collections.<String>emptySet());
    }

    public ConfLayerDriver(Set<String> vanillaBiomeNames) {
        this.vanillaBiomeNames = Collections.unmodifiableSet(
                new java.util.HashSet<String>(vanillaBiomeNames));
        for (LayerSpec spec : STATIC_LAYER_TABLE) {
            layersById.put(spec.id(), new LayerState(spec));
        }
        reindex();
    }

    /** 根据当前图层表重建通道和分类索引。 */
    private void reindex() {
        channelIndex.clear();
        List<LayerState> zones = new ArrayList<>();
        List<LayerState> biomes = new ArrayList<>();
        for (LayerState layer : layersById.values()) {
            channelIndex.computeIfAbsent(layer.spec.name(), key -> new ArrayList<>()).add(layer);
            if (layer.spec.name().startsWith(LogicChannels.ZONE_PREFIX)) {
                zones.add(layer);
            } else if (layer.spec.name().startsWith(LogicChannels.BIOME_PREFIX)) {
                biomes.add(layer);
            }
        }
        zoneLayers = Collections.unmodifiableList(
                new ArrayList<LayerState>(zones));
        biomeLayers = Collections.unmodifiableList(
                new ArrayList<LayerState>(biomes));
    }

    /**
     * 同步获取固定及自动发现的图层。初次初始化或调用 {@link #releaseAll()} 后，
     * 没有活动句柄时才能调用本方法。可选目录为空或不存在时跳过对应类别。
     *
     * <p>普通层获取失败时记录警告，在状态快照中标记为未加载，跳过更新并在重载时重试。
     * 四个时段必须成组启用，缺少端点时整组释放，以免插值中断或露出底层配置。
     * 缺少 water.conf 则释放全部已获取的图层并禁用驱动。
     *
     * @return 水下层获取成功且驱动已启用时返回真
     */
    public boolean acquireAll(RemixAPI remixApi, Path gameDir) {
        return acquireAll(new RemixConfigLayerApi(remixApi), gameDir);
    }

    /** 供测试替换运行时的入口，生产代码使用 RemixAPI 重载。 */
    boolean acquireAll(ConfigLayerApi configLayerApi, Path gameDir) {
        this.configLayerApi = configLayerApi;
        this.gameDir = gameDir;
        rebuildLayerStates();
        if (!acquireMissing(true)) {
            return false;
        }
        disableIncompleteTimeFamily();
        lastFrameNanos = 0;
        active = true;
        return true;
    }

    /** 模组配置根目录位于游戏目录下的 rtx-remix/mods/minecraft-logic。 */
    private Path modRoot() {
        return gameDir.resolve("rtx-remix").resolve("mods").resolve("minecraft-logic");
    }

    /** 取当前图层的配置根目录。只有加入过世界配置目录后才会建立世界来源的图层。 */
    private Path rootFor(LayerSource source) {
        if (source == LayerSource.WORLD) {
            return Objects.requireNonNull(worldConfRoot, "world layer outside a joined world");
        }
        return modRoot();
    }

    /** 只获取尚未持有句柄的图层。世界加入后可重复调用，不影响已经运行的通用层。 */
    private boolean acquireMissing(boolean waterGates) {
        for (LayerState layer : layersById.values()) {
            if (layer.handle != 0) {
                continue;
            }
            Path confPath = rootFor(layer.spec.source())
                    .resolve(layer.spec.confPath()).toAbsolutePath();
            try {
                layer.handle = configLayerApi.acquireConfigLayer(
                        confPath.toString(), layer.spec.priority(), layer.spec.blendThreshold());
            } catch (RemixException e) {
                if (waterGates && acquireFailureDisablesDriver(layer.spec.name())) {
                    LOGGER.error("Failed to acquire conf layer {} from {}: {} (code: {}) - conf-layer driving disabled",
                            layer.spec.name(), confPath, e.getMessage(), e.getErrorCode());
                    releaseAll();
                    return false;
                }
                LOGGER.warn("Failed to acquire conf layer {} from {}: {} (code: {}) - layer skipped "
                        + "(retry with /rtx conf reload)",
                        layer.spec.name(), confPath, e.getMessage(), e.getErrorCode());
                layer.handle = 0;
                continue;
            }
            layer.lastSent = 0.0f; // 每次获取句柄时图层强度均从零开始。
            layer.inert = !confFileSetsOptions(confPath);
            LOGGER.info("Acquired {} conf layer {} (priority {}, threshold {}): {}",
                    layer.spec.source() == LayerSource.WORLD ? "world" : "mod",
                    layer.spec.name(), layer.spec.priority(), layer.spec.blendThreshold(), confPath);
        }
        return true;
    }

    /** 从单人存档的 rtx-remix/confs 目录添加地图配置。地图可以只覆盖部分选项，加载失败不影响模组原有配置。未启用驱动或存档未提供配置时无需处理。 */
    public void onWorldJoin(Path worldDir) {
        if (!active || worldDir == null) {
            return;
        }
        Path root = worldDir.resolve("rtx-remix");
        if (!Files.isDirectory(root.resolve("confs"))) {
            releaseWorldLayers(); // 先释放旧世界配置，避免跨世界残留。
            worldConfRoot = null;
            rebuildLayerStates();
            return;
        }
        releaseWorldLayers();
        worldConfRoot = root;
        rebuildLayerStates();
        acquireMissing(false);
    }

    /** 释放当前世界专属配置，模组的通用配置继续生效。 */
    public void onWorldLeave() {
        if (worldConfRoot == null) {
            return;
        }
        releaseWorldLayers();
        worldConfRoot = null;
        rebuildLayerStates();
    }

    private void releaseWorldLayers() {
        for (LayerState layer : layersById.values()) {
            if (layer.spec.source() == LayerSource.WORLD) {
                releaseLayer(layer);
            }
        }
    }

    /** 固定时间表依赖四个端点。缺失端点会使效果突然落到低优先级配置，因此禁用不完整的整个时段组。 */
    private void disableIncompleteTimeFamily() {
        boolean complete = true;
        for (LayerState layer : layersById.values()) {
            if (isTimeLayer(layer) && layer.handle == 0) {
                complete = false;
                break;
            }
        }
        if (complete) {
            return;
        }

        LOGGER.warn("Time-of-day conf family is incomplete; disabling dawn, day, dusk, and night "
                + "together (retry with /rtx conf reload)");
        for (LayerState layer : layersById.values()) {
            if (!isTimeLayer(layer)) {
                continue;
            }
            releaseLayer(layer);
            layer.target = 0.0f;
            layer.current = 0.0f;
            layer.lastSent = 0.0f;
            layer.sendFailureLogged = false;
        }
    }

    private static boolean isTimeLayer(LayerState layer) {
        return layer.spec.name().startsWith(LogicChannels.TIME_PREFIX);
    }

    /** 只有水下配置获取失败才会禁用整个驱动，因为它替代了原先独立的水下体积光路径。 */
    static boolean acquireFailureDisablesDriver(String layerName) {
        return LogicChannels.UNDERWATER.equals(layerName);
    }

    /** 运行时识别可选空白、由字母数字及下划线和句点组成的键、可选空白和等号；注释等其他行不设置选项。 */
    private static final Pattern OPTION_LINE = Pattern.compile("\\s*[A-Za-z0-9._]*\\s*=");

    /** 判断配置中是否实际设置了选项。空配置仍可成功加载和平滑过渡，但不应触发画面变化。 */
    static boolean confSetsOptions(String contents) {
        String[] lines = contents.split("\\r?\\n|\\r");
        for (String line : lines) {
            if (OPTION_LINE.matcher(line).lookingAt()) {
                return true;
            }
        }
        return false;
    }

    /** 按 Latin-1 检查运行时刚解析的配置。赋值语法为 ASCII，注释中的其他编码不应使检查失败。 */
    private static boolean confFileSetsOptions(Path confPath) {
        try {
            return confSetsOptions(new String(
                    Files.readAllBytes(confPath),
                    StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            LOGGER.warn("Could not read {} to check whether it sets options: {}", confPath, e.getMessage());
            return true;
        }
    }

    /** 重新构建固定、群系和区域图层。保留仍存在图层的平滑强度，避免重载时所有效果从零开始。 */
    private void rebuildLayerStates() {
        Path modDir = modRoot();
        List<LayerSpec> specs = new ArrayList<>(STATIC_LAYER_TABLE);
        specs.addAll(biomeRowsFromStems(
                scanConfStems(modDir, "biomes"),
                LayerSource.MOD,
                vanillaBiomeNames));
        specs.addAll(zoneRowsFromStems(scanConfStems(modDir, "zones"), LayerSource.MOD));
        if (worldConfRoot != null) {
            specs.addAll(biomeRowsFromStems(
                    scanConfStems(worldConfRoot, "biomes"),
                    LayerSource.WORLD,
                    vanillaBiomeNames));
            specs.addAll(zoneRowsFromStems(scanConfStems(worldConfRoot, "zones"), LayerSource.WORLD));
        }
        Map<String, LayerState> rebuilt = new LinkedHashMap<>();
        for (LayerSpec spec : specs) {
            LayerState existing = layersById.get(spec.id());
            if (existing != null && existing.spec.equals(spec)) {
                rebuilt.put(spec.id(), existing);
            } else {
                if (existing != null) {
                    releaseLayer(existing);
                }
                rebuilt.put(spec.id(), new LayerState(spec));
            }
        }
        // 移出目录的图层须先归还句柄。
        for (Map.Entry<String, LayerState> entry : layersById.entrySet()) {
            if (!rebuilt.containsKey(entry.getKey())) {
                releaseLayer(entry.getValue());
            }
        }
        layersById.clear();
        layersById.putAll(rebuilt);
        reindex();
    }

    /** 只读取配置目录直属 .conf 文件的主名。群系和区域目录均可选，缺少目录等同于空列表。 */
    private static List<String> scanConfStems(Path modDir, String directoryName) {
        Path confDir = modDir.resolve("confs").resolve(directoryName);
        if (!Files.isDirectory(confDir)) {
            return Collections.emptyList();
        }
        List<String> stems = new ArrayList<>();
        try (Stream<Path> files = Files.list(confDir)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String fileName = file.getFileName().toString();
                if (fileName.endsWith(".conf") && Files.isRegularFile(file)) {
                    stems.add(fileName.substring(0, fileName.length() - ".conf".length()));
                }
            }
        } catch (IOException e) {
            LOGGER.error("Failed to scan {} for confs: {}", confDir, e.getMessage());
        }
        return stems;
    }

    /** 只要任一来源成功获取了当前通道就返回真，可供命令判断区域是否已有对应配置。 */
    public boolean hasAcquiredLayer(String channel) {
        for (LayerState layer : channelIndex.getOrDefault(
                channel, Collections.<LayerState>emptyList())) {
            if (layer.handle != 0) {
                return true;
            }
        }
        return false;
    }

    /** 由渲染线程在每帧更新相机时调用，计算各层目标、平滑指定图层，并向运行时发送有变化的强度。 */
    public void update(FrameContext frame, ZoneRegistry zones) {
        if (!active) {
            return;
        }
        float dtSeconds = frameDtSeconds();

        setTarget(LogicChannels.UNDERWATER, frame.underwater() ? 1.0f : 0.0f);
        setTarget(
                LogicChannels.VIEW_DISTANCE,
                clamp(frame.viewDistanceStrength(), 0.0f, 1.0f));
        // 时段层只遵循主世界的昼夜时钟，其他维度不贡献时段强度。
        TimeLayerStrengths time = frame.overworld()
                ? timeLayerStrengths(frame.timeOfDay())
                : TimeLayerStrengths.ZERO;
        setTarget(LogicChannels.TIME_DAWN, time.dawn());
        setTarget(LogicChannels.TIME_DAY, time.day());
        setTarget(LogicChannels.TIME_DUSK, time.dusk());
        setTarget(LogicChannels.TIME_NIGHT, time.night());
        boolean weatherMoving = targetWeather(
                frame.rainGradient(), frame.thunderGradient());

        // 每帧只查询一次相机位置的原版群系。找不到匹配配置或位于模组群系时，让原有群系层淡出。
        String biomeLayerName = frame.biomePath() == null
                ? null
                : LogicChannels.BIOME_PREFIX + frame.biomePath();
        for (LayerState layer : biomeLayers) {
            layer.target = layer.spec.name().equals(biomeLayerName) ? 1.0f : 0.0f;
        }

        // 同一通道的多个区域已由注册表取最大值。最后一个区域被删除或世界更换后，该通道应回到零。
        Map<String, Float> weights = zones.channelWeights(
                frame.cameraX(), frame.cameraY(), frame.cameraZ());
        for (LayerState layer : zoneLayers) {
            layer.target = weights.getOrDefault(layer.spec.name(), 0.0f);
        }

        // 其他目标决定体积光介质，本层决定缓存能信任多少历史，因此必须最后计算。
        setTarget(LogicChannels.VOLUMETRICS_SETTLING,
                settling.advance(weatherMoving || anySmoothedLayerEasing(), dtSeconds));

        for (LayerState layer : layersById.values()) {
            if (layer.handle == 0) {
                continue; // 未取得句柄的层由重载流程重试。
            }
            advance(layer, dtSeconds);
            sendIfChanged(layer);
        }
    }

    /** 根据原版降雨和雷暴渐变设置天气层，并检测相对上一帧的变化，以捕获天气过渡的起点。 */
    private boolean targetWeather(float rain, float thunder) {
        boolean moving = moved(lastRainGradient, rain) || moved(lastThunderGradient, thunder);
        lastRainGradient = rain;
        lastThunderGradient = thunder;
        setTarget(LogicChannels.WEATHER_RAIN, rain);
        setTarget(LogicChannels.WEATHER_THUNDER, thunder);
        return moving;
    }

    /** 当前游戏版本提供的逐帧状态。 */
    public interface FrameContext {
        boolean underwater();
        float viewDistanceStrength();
        boolean overworld();
        long timeOfDay();
        String biomePath();
        double cameraX();
        double cameraY();
        double cameraZ();
        float rainGradient();
        float thunderGradient();
    }

    /** 仅当已经获取且确实设置了选项的平滑层仍在过渡时返回真，忽略无效配置的强度变化。 */
    private boolean anySmoothedLayerEasing() {
        for (LayerState layer : layersById.values()) {
            if (layer.handle != 0 && layer.spec.smoothed() && !layer.inert
                    && moved(layer.current, layer.target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 先释放再重新获取全部图层。运行时按路径和优先级复用句柄，只有先释放才能确保重新解析文件。
     * 重载时重新扫描模组目录及当前世界的群系与区域目录，发现新增配置、移除已删除配置，
     * 并重试上次加载失败的图层。保留已有图层的混合强度，下次更新时重新发送，新图层从零开始。
     *
     * @return 重载完成且驱动恢复工作时返回真
     */
    public boolean reload() {
        if (configLayerApi == null || gameDir == null) {
            return false;
        }
        releaseAll();
        return acquireAll(configLayerApi, gameDir);
    }

    /** 释放全部已获取的图层，受影响的选项在运行时恢复到下层值。 */
    public void releaseAll() {
        active = false;
        for (LayerState layer : layersById.values()) {
            releaseLayer(layer);
        }
    }

    private void releaseLayer(LayerState layer) {
        if (layer.handle == 0) {
            return;
        }
        releaseHandle(layer.handle, layer.spec.name());
        layer.handle = 0;
    }

    /** 归还单个句柄。调用者已放弃该层，因此释放失败只记录错误，不保留待重试状态。 */
    private void releaseHandle(long handle, String layerName) {
        try {
            configLayerApi.releaseConfigLayer(handle);
        } catch (RemixException e) {
            LOGGER.error("Failed to release conf layer {}: {} (code: {})",
                    layerName, e.getMessage(), e.getErrorCode());
        }
    }

    /** 供配置状态命令读取的单层快照，名称采用含来源的唯一标识，便于区分同名世界层和模组层。 */
    public static final class LayerStatus {
        private final String name;
        private final float strength;
        private final boolean acquired;

        public LayerStatus(String name, float strength, boolean acquired) {
            this.name = name;
            this.strength = strength;
            this.acquired = acquired;
        }

        public String name() { return name; }
        public float strength() { return strength; }
        public boolean acquired() { return acquired; }
    }

    /** 共享已经传入配置层的天气强度，供其他渲染系统使用。 */
    public static final class WeatherStrengths {
        private final float rain;
        private final float thunder;

        public WeatherStrengths(float rain, float thunder) {
            this.rain = rain;
            this.thunder = thunder;
        }

        public float rain() { return rain; }
        public float thunder() { return thunder; }
    }

    public WeatherStrengths weatherStrengths() {
        return new WeatherStrengths(
                currentStrength(LogicChannels.WEATHER_RAIN),
                currentStrength(LogicChannels.WEATHER_THUNDER));
    }

    private float currentStrength(String channel) {
        float strength = 0.0f;
        for (LayerState layer : channelIndex.getOrDefault(
                channel, Collections.<LayerState>emptyList())) {
            strength = Math.max(strength, layer.current);
        }
        return strength;
    }

    /** 按名称返回各层状态。未取得句柄的层显式标记为未加载，不显示可能误导的强度。 */
    public List<LayerStatus> snapshot() {
        List<LayerStatus> snapshot = new ArrayList<>(layersById.size());
        for (LayerState layer : layersById.values()) {
            snapshot.add(new LayerStatus(layer.spec.id(), layer.current, layer.handle != 0));
        }
        snapshot.sort(Comparator.comparing(LayerStatus::name));
        return snapshot;
    }

    /** 移除世界来源标记，使分类检查只针对逻辑通道名。 */
    private static String channelOf(String layerId) {
        return layerId.startsWith(WORLD_ID_PREFIX) ? layerId.substring(WORLD_ID_PREFIX.length()) : layerId;
    }

    // /rtx conf status 默认视图的上限。
    /** 生效层列表的最大行数，包含溢出提示。 */
    static final int STATUS_ACTIVE_LINE_CAP = 10;
    /** 超过此数量时将加载失败的配置层按类别汇总。 */
    static final int STATUS_UNACQUIRED_LIST_CAP = 5;

    /**
     * 将快照格式化为 /rtx conf status 的默认视图。空闲层仅在摘要中计数，
     * 强度为正的配置层（包括正在淡出的层）超出上限时用末行提示其余数量。
     * 加载失败的层只占一行，数量较多时按类别统计，以免刷屏。
     * 完整列表由命令的 status all 分支直接生成。
     */
    public static List<String> formatStatusSummary(List<LayerStatus> layers) {
        List<LayerStatus> activeLayers = new ArrayList<>();
        List<LayerStatus> unacquiredLayers = new ArrayList<>();
        int idle = 0;
        for (LayerStatus layer : layers) {
            if (!layer.acquired()) {
                unacquiredLayers.add(layer);
            } else if (layer.strength() > 0.0f) {
                activeLayers.add(layer);
            } else {
                idle++;
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add(String.format("配置层：%d 个生效，%d 个空闲，%d 个加载失败",
                activeLayers.size(), idle, unacquiredLayers.size()));
        int shownActive = activeLayers.size() <= STATUS_ACTIVE_LINE_CAP
                ? activeLayers.size() : STATUS_ACTIVE_LINE_CAP - 1;
        for (int i = 0; i < shownActive; i++) {
            lines.add("  " + activeLayers.get(i).name() + " = " + activeLayers.get(i).strength());
        }
        if (shownActive < activeLayers.size()) {
            lines.add("  另有 " + (activeLayers.size() - shownActive)
                    + " 个生效的配置层（见 /rtx conf status all）");
        }
        if (!unacquiredLayers.isEmpty()) {
            if (unacquiredLayers.size() <= STATUS_UNACQUIRED_LIST_CAP) {
                StringBuilder names = new StringBuilder();
                for (LayerStatus layer : unacquiredLayers) {
                    if (names.length() > 0) {
                        names.append(", ");
                    }
                    names.append(layer.name());
                }
                lines.add("  加载失败：" + names + "（见日志）");
            } else {
                int biomes = 0;
                int zones = 0;
                int weather = 0;
                int time = 0;
                int viewDistance = 0;
                int volumetricSettling = 0;
                int other = 0;
                boolean water = false;
                for (LayerStatus layer : unacquiredLayers) {
                    // 按通道分类，世界配置和对应的模组配置计入同一类。
                    String channel = channelOf(layer.name());
                    if (channel.startsWith(LogicChannels.BIOME_PREFIX)) {
                        biomes++;
                    } else if (channel.startsWith(LogicChannels.ZONE_PREFIX)) {
                        zones++;
                    } else if (channel.startsWith(LogicChannels.TIME_PREFIX)) {
                        time++;
                    } else if (channel.equals(LogicChannels.UNDERWATER)) {
                        water = true;
                    } else if (channel.equals(LogicChannels.VIEW_DISTANCE)) {
                        viewDistance++;
                    } else if (channel.equals(LogicChannels.VOLUMETRICS_SETTLING)) {
                        volumetricSettling++;
                    } else if (channel.equals(LogicChannels.WEATHER_RAIN)
                            || channel.equals(LogicChannels.WEATHER_THUNDER)) {
                        weather++;
                    } else {
                        other++;
                    }
                }
                StringBuilder categories = new StringBuilder();
                appendCategoryCount(categories, biomes, "生物群系");
                appendCategoryCount(categories, weather, "天气");
                appendCategoryCount(categories, time, "时间");
                appendCategoryCount(categories, zones, "区域");
                appendCategoryCount(categories, viewDistance, "视距");
                appendCategoryCount(categories, volumetricSettling, "体积光稳定");
                appendCategoryCount(categories, other, "其他");
                if (water) {
                    if (categories.length() > 0) {
                        categories.append(", ");
                    }
                    categories.append("水下");
                }
                lines.add("  加载失败：" + categories + "（见日志或 /rtx conf status all）");
            }
        }
        return lines;
    }

    private static void appendCategoryCount(StringBuilder out, int count, String category) {
        if (count == 0) {
            return;
        }
        if (out.length() > 0) {
            out.append(", ");
        }
        out.append(category).append(' ').append(count);
    }

    public boolean isActive() {
        return active;
    }

    /** 同时更新通道上所有图层的目标，保证两个来源使用同一游戏输入。 */
    private void setTarget(String channel, float target) {
        for (LayerState layer : channelIndex.getOrDefault(
                channel, Collections.<LayerState>emptyList())) {
            layer.target = target;
        }
    }

    private void advance(LayerState layer, float dtSeconds) {
        layer.current = layer.spec.smoothed()
                ? smoothStep(layer.current, layer.target, dtSeconds)
                : layer.target;
    }

    /** 按经过的秒数向目标指数衰减，差值小于 SNAP_EPSILON 后精确抵达目标。 */
    static float smoothStep(float current, float target, float dtSeconds) {
        float decay = (float) Math.pow(2.0, -SMOOTHING_FACTOR * dtSeconds);
        float next = target + (current - target) * decay;
        if (Math.abs(next - target) < SNAP_EPSILON) {
            return target;
        }
        return next;
    }

    /** 过渡期间相对上次成功发送值累积小变化，超过 SEND_EPSILON 时再调用 JNI；到达目标时仍需发送尚未同步的最终值。 */
    static boolean shouldSend(float value, float target, float lastSent) {
        if (value == lastSent) {
            return false;
        }
        return value == target || Math.abs(value - lastSent) > SEND_EPSILON;
    }

    /** 与发送判定使用同一容差，使运行时能收到的变化也能触发相应的稳定处理。 */
    static boolean moved(float from, float to) {
        return Math.abs(to - from) > SEND_EPSILON;
    }

    private void sendIfChanged(LayerState layer) {
        if (!shouldSend(layer.current, layer.target, layer.lastSent)) {
            return;
        }
        try {
            configLayerApi.setConfigLayerBlending(
                    layer.handle, layer.current, layer.spec.blendThreshold());
            layer.lastSent = layer.current;
            layer.sendFailureLogged = false;
        } catch (RemixException e) {
            // 失败时不更新 lastSent，下一帧继续尝试且不影响本帧其他图层。每段连续失败只记录一次日志。
            if (!layer.sendFailureLogged) {
                layer.sendFailureLogged = true;
                LOGGER.error("Failed to set conf layer {} blending: {} (code: {}) - retrying each "
                        + "frame (further failures logged after the next success)",
                        layer.spec.name(), e.getMessage(), e.getErrorCode());
            }
        }
    }

    private float frameDtSeconds() {
        long now = System.nanoTime();
        long previous = lastFrameNanos;
        lastFrameNanos = now;
        if (previous == 0) {
            return 0.0f;
        }
        return clamp(
                (now - previous) / 1.0e9f,
                0.0f,
                MAX_FRAME_DT_SECONDS);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
