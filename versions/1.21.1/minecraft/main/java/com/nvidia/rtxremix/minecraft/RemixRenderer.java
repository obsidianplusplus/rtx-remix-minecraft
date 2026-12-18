/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.nvidia.rtxremix.core.CrashReportTags;
import com.nvidia.rtxremix.core.LauncherAccountOptions;
import com.nvidia.rtxremix.core.HostGraphicsIntegration;
import com.nvidia.rtxremix.core.RemixAssetStores;
import com.nvidia.rtxremix.core.RendererFrameCoordinator;
import com.nvidia.rtxremix.core.RemixRendererSession;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RuntimeHome;
import com.nvidia.rtxremix.core.JoinBurstHold;
import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.CameraType;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixTexture;
import com.nvidia.rtxremix.minecraft.benchmark.BenchmarkController;
import com.nvidia.rtxremix.minecraft.light.LightManager;
import com.nvidia.rtxremix.minecraft.logic.ViewDistanceFade;
import com.nvidia.rtxremix.minecraft.profiling.PerformanceTimer;
import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import com.nvidia.rtxremix.minecraft.settings.PostProcessingSettings;
import com.nvidia.rtxremix.minecraft.sky.SkyRenderer;
import com.nvidia.rtxremix.minecraft.sky.AtmosphericSkyGenerator;
import com.nvidia.rtxremix.minecraft.sky.MinecraftSkyResourceSource;
import com.nvidia.rtxremix.minecraft.sky.SkyFrame;
import com.nvidia.rtxremix.minecraft.sky.SkyLightRenderer;
import com.nvidia.rtxremix.minecraft.sky.SkyLightState;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.terrain.MinecraftTerrainHost;
import com.nvidia.rtxremix.minecraft.texture.AtlasAnimationForwarder;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.texture.MinecraftBlockAtlasSource;
import com.nvidia.rtxremix.minecraft.texture.MinecraftParticleAtlasSource;
import com.nvidia.rtxremix.minecraft.texture.ParticleAtlasManager;
import com.nvidia.rtxremix.minecraft.particle.RemixParticleRenderer.PreparedFrame;
import com.nvidia.rtxremix.minecraft.particle.RemixParticleRenderer;
import com.nvidia.rtxremix.minecraft.particle.MinecraftParticleCapture;
import com.nvidia.rtxremix.minecraft.weather.RemixWeatherRenderer;
import com.nvidia.rtxremix.minecraft.camera.CameraController;
import com.nvidia.rtxremix.minecraft.logic.ConfLayerDriver;
import com.nvidia.rtxremix.minecraft.logic.MinecraftGameplayFrameContext;
import com.nvidia.rtxremix.minecraft.logic.ZoneRegistry;
import com.nvidia.rtxremix.minecraft.entity.EntityRenderContext;
import com.nvidia.rtxremix.minecraft.entity.RemixBlockDamagePass;
import com.nvidia.rtxremix.minecraft.entity.RemixBlockEntityPass;
import com.nvidia.rtxremix.minecraft.entity.RemixBlockOutlinePass;
import com.nvidia.rtxremix.minecraft.entity.RemixEntityPass;
import com.nvidia.rtxremix.minecraft.entity.RemixEntitySubmitter;
import com.nvidia.rtxremix.minecraft.entity.MinecraftEntitySubmissionAdapter;
import com.nvidia.rtxremix.minecraft.entity.MinecraftEntityTextureSource;
import com.nvidia.rtxremix.minecraft.entity.RemixFirstPersonPass;
import com.nvidia.rtxremix.minecraft.cloud.CloudRenderer;
import com.nvidia.rtxremix.minecraft.cloud.MinecraftCloudCapture;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.SharedConstants;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 渲染线程上连接 Minecraft 世界与 RTX Remix 运行时的入口。协调相机、世界捕获、资源重载和逐帧提交，场景资源的生命周期由共享渲染层管理。 */
public class RemixRenderer {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixRenderer.class);

    /** 决定 Remix 调用中的致命错误是否交给运行时报告。关闭后由 HotSpot 记录，hs_err_pid 日志会保留进入本地调用前的 Java 栈。 */
    private static final boolean FORWARD_REMIX_FAULTS =
            Boolean.parseBoolean(System.getProperty("rtxremix.forwardRemixFaults", "true"));

    /** 仅供验证崩溃报告路径。在指定帧数后，runtime 在渲染线程的 Remix 调用内触发故障，jvm 则在同一调用下的 jvm.dll 中触发。 */
    private static final String FAULT_IN_REMIX_CALL = System.getProperty("rtxremix.debug.faultInRemixCall", "");
    private static final int FAULT_IN_REMIX_CALL_FRAME = 120;

    // Remix API 实例。
    private RemixAPI remixApi;
    private RemixRendererSession rendererSession;
    private RemixAssetStores assetStores;
    private RendererScene rendererScene;
    private boolean initialized = false;
    private boolean shutdown;
    private final HostGraphicsIntegration graphicsIntegration;
    private int presentedFrames = 0;

    private final RenderOrigin renderOrigin = new RenderOrigin(this::moveRemixWorldOrigin);

    // 构建和高频调用使用的非持有引用，资源生命周期由 RendererScene 统一管理。
    private ChunkManager chunkManager;
    // 通过命令方块和命令定义的区域。客户端与服务端均可能写入，渲染线程读取。
    private final ZoneRegistry zoneRegistry = new ZoneRegistry();
    // 逐帧驱动游戏逻辑对应的配置层，初始化时获取，关闭渲染器时释放。
    private ConfLayerDriver confLayerDriver;
    private final MinecraftGameplayFrameContext gameplayFrameContext =
            new MinecraftGameplayFrameContext();
    private LightManager lightManager;
    private SkyLightRenderer skyLightRenderer;
    private SkyRenderer skyRenderer;
    private CloudRenderer cloudRenderer;
    private MinecraftCloudCapture cloudCapture;
    private BlockTextureManager textureManager;
    private PostProcessingSettings postProcessingSettings;
    
    // 沿用原版实体绘制流程捕获模型，再提交蒙皮几何。
    private RemixEntityPass entityPass;
    private RemixEntitySubmitter entitySubmitter;
    private final WorldCameraPose cameraPose = new WorldCameraPose();
    private RemixFirstPersonPass firstPersonPass;

    // 在原版分派方块实体时就地捕获并提交。
    private RemixBlockEntityPass blockEntityPass;
    private boolean entityAtlasPreloadPending = true;

    // 在原版绘制方块破坏效果的位置捕获裂纹并提交。
    private RemixBlockDamagePass blockDamagePass;

    // 通过加载器事件捕获选中方块的轮廓，动态提交至 Remix。
    private RemixBlockOutlinePass blockOutlinePass;

    // 粒子图集管理及逐帧渲染。
    private ParticleAtlasManager particleAtlasManager;
    private RemixParticleRenderer particleRenderer;
    private MinecraftParticleCapture particleCapture;
    private RemixWeatherRenderer weatherRenderer;
    private final ExecutorService particleExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "RTX Remix Particles");
        thread.setDaemon(true);
        return thread;
    });
    private volatile CompletableFuture<ParticleRenderResult> particleRenderFuture;
    private final RendererFrameCoordinator frameCoordinator =
            new RendererFrameCoordinator();
    private final RendererFrameCoordinator.Host frameHost = new MinecraftFrameHost();
    private final Runnable additionalHostPasses = this::renderAdditionalHostPasses;
    private int compositeColorTexture;
    private ClientLevel frameWorld;
    private Camera frameCamera;
    private Vec3 frameCameraPos;
    private float frameTickDelta;
    private CompletableFuture<ParticleRenderResult> frameParticleFuture;
    private boolean frameEntityClosed;
    private ProfileScope frameProfileScope;
    // 双缓冲保留第 N 帧准备的粒子，在第 N+1 帧提交。
    private PreparedFrame pendingParticleFrame;
    private long particleNanosThisFrame;
    /** 记录粒子准备时所属的世界，切换世界后不得提交旧数据。 */
    private ClientLevel pendingParticleFrameWorld;
    
    // 任意线程可设置延迟操作标记，具体操作只在渲染线程执行。
    private volatile boolean pendingTextureReload = false;
    private volatile boolean pendingTerrainRecaptureAfterTextureReload = false;
    private final RendererScene.ResourceReloadHooks resourceReloadHooks =
            new RendererScene.ResourceReloadHooks() {
                @Override
                public void discardEntityPoseSnapshots() {
                    if (entityPass != null) {
                        entityPass.discardPoseSnapshots();
                    }
                }

                @Override
                public void cleanupHostRenderResources() {
                    if (weatherRenderer != null) {
                        weatherRenderer.cleanup();
                    }
                }
            };
    
    // 性能计时和基准测试。
    private final PerformanceTimer perfTimer = new PerformanceTimer();
    private final CameraController cameraController = new CameraController();
    private final BenchmarkController benchmarkController = new BenchmarkController(cameraController);
    private int perfCamera = -1;
    private int perfLights = -1;
    private int perfChunkGen = -1;
    private int perfChunkDraw = -1;
    private int perfEntities = -1;
    private int perfSky = -1;
    private int perfClouds = -1;
    private int perfCloudGen = -1;
    private int perfAtlas = -1;
    private int perfSubmit = -1;
    private int cntEntities = -1;
    private int cntEntLayers = -1;
    private int cntEntDraws = -1;
    private int cntEntBones = -1;
    private int cntEntMeshCreates = -1;
    private int cntCloudVisible = -1;
    private int cntCloudInstances = -1;
    private int cntCloudPaletteCreates = -1;
    private int cntCloudDraws = -1;
    private int cntCloudVertices = -1;
    private int cntCloudTriangles = -1;
    private int cntEntSkipped = -1;
    private int perfEntCapture = -1;
    private int perfEntSubmit = -1;
    private int perfEntOffSweep = -1;
    private int cntEntOffFrustum = -1;
    private int cntEntOffDraws = -1;
    private int cntEntOffReused = -1;
    private int cntEntPoolSize = -1;
    private int perfBlockEntityCapture = -1;
    private int perfBlockEntitySubmit = -1;
    private int cntBlockEntities = -1;
    private int cntBlockEntityParts = -1;
    private int cntBlockEntityMeshCreates = -1;
    private long lastCameraMediumHandle = Long.MIN_VALUE;
    private final ViewDistanceFade viewDistanceFade = new ViewDistanceFade();
    private int perfParticles = -1;
    private int cntParticles = -1;
    private int cntParticleDraws = -1;
    private int cntParticleDynamicQuads = -1;
    private int cntParticleNewSlots = -1;
    private int cntParticleRemovedSlots = -1;
    private int cntParticleCapacityGrows = -1;
    private int cntParticleCapacity = -1;
    private int cntParticleMeshUpdates = -1;
    
    public RemixRenderer() {
        this(MinecraftPlatform.services().createGraphicsIntegration());
    }

    RemixRenderer(HostGraphicsIntegration graphicsIntegration) {
        this.graphicsIntegration = java.util.Objects.requireNonNull(
                graphicsIntegration, "graphicsIntegration");
        PerformanceTimer.setProfileSink(new PerformanceTimer.ProfileSink() {
            @Override
            public boolean isEnabled() {
                return ProfileScope.isDeepProfilingEnabled();
            }

            @Override
            public void plot(String name, double value) {
                ProfileScope.plot(name, value);
            }

            @Override
            public PerformanceTimer.ProfileScopeHandle begin(String name) {
                final ProfileScope scope = ProfileScope.begin(name);
                return new PerformanceTimer.ProfileScopeHandle() {
                    @Override
                    public PerformanceTimer.ProfileScopeHandle vertexCount(int value) {
                        scope.vertexCount(value);
                        return this;
                    }

                    @Override
                    public PerformanceTimer.ProfileScopeHandle surfaceCount(int value) {
                        scope.surfaceCount(value);
                        return this;
                    }

                    @Override
                    public PerformanceTimer.ProfileScopeHandle bytes(long value) {
                        scope.bytes(value);
                        return this;
                    }

                    @Override
                    public void close() {
                        scope.close();
                    }
                };
            }
        });
    }
    
    /** 使用 Minecraft 的窗口初始化 RTX Remix 运行时。 */
    public void initialize() {
        LOGGER.info("Initializing RTX Remix renderer...");

        try {
            lastCameraMediumHandle = Long.MIN_VALUE;

            StartupInfo startupInfo = graphicsIntegration.prepareStartup();
            Path gameDir = MinecraftPlatform.services().gameDirectory();
            Path dll = runtimeDll(gameDir);
            if (!Files.isRegularFile(dll)) {
                throw new IllegalStateException("RTX Remix runtime not found at " + dll
                        + "; reinstall the mod or run gradlew setupRuntime");
            }
            LOGGER.info("Loading Remix from: {}", dll);

            String dllPath = dll.toAbsolutePath().toString();
            RuntimeHome runtimeHome = RuntimeHome.resolve(
                    gameDir, Path.of(RemixAPI.processWorkingDirectory(dllPath)), System::getenv);
            if (!runtimeHome.environment().isEmpty()) {
                LOGGER.info("The working directory {} is not the game directory {}, so RTX Remix "
                        + "is pointed at the game directory through {}",
                        runtimeHome.workingDirectory(), runtimeHome.home(),
                        runtimeHome.environment().keySet());
            }
            for (String warning : runtimeHome.warnings()) {
                LOGGER.warn(warning);
            }
            // 通过 RTXREMIX_EXTRA_RTXCONF 临时覆盖本次运行的配置，用分号分隔多个键值对。
            String extraConf = System.getenv("RTXREMIX_EXTRA_RTXCONF");
            Map<String, String> extraOverrides =
                    RemixRendererSession.parseConfigOverrides(extraConf);
            for (Map.Entry<String, String> entry : extraOverrides.entrySet()) {
                LOGGER.info(
                        "RTXREMIX_EXTRA_RTXCONF: {} = {}",
                        entry.getKey(),
                        entry.getValue());
            }
            // 在 startup() 前写入标签，使运行时首次读取选项时就能看到它们。
            String crashReportTags = CrashReportTags.optionValue(
                    MinecraftPlatform.services().modVersion(),
                    SharedConstants.getCurrentVersion().getName(),
                    MinecraftPlatform.services().loaderId());
            LOGGER.info("Crash report tags: {}", crashReportTags);
            Map<String, String> configOverrides = new LinkedHashMap<>();
            configOverrides.put(CrashReportTags.OPTION, crashReportTags);
            configOverrides.putAll(extraOverrides);

            RemixRendererSession.OpenResult opened = RemixRendererSession.open(
                    dllPath,
                    runtimeHome,
                    startupInfo,
                    LauncherAccountOptions.ALL,
                    configOverrides);
            rendererSession = opened.session();
            remixApi = rendererSession.api();
            if (!opened.crashDirectorySet()) {
                LOGGER.warn("{} is too long a path for the bridge's crash files; they go to "
                        + "crash\\ under the working directory, {}",
                        runtimeHome.crashDirectory(), runtimeHome.workingDirectory());
            }
            if (!FORWARD_REMIX_FAULTS) {
                remixApi.setFaultForwarding(false);
                LOGGER.info("Native crashes in Remix calls go to hs_err_pid*.log, "
                        + "as rtxremix.forwardRemixFaults=false asks");
            }
            if (Boolean.getBoolean("rtxremix.crashDumpDetail")) {
                remixApi.setCrashDumpDetail(true);
                LOGGER.warn("rtxremix.crashDumpDetail is on: a crash dump in crash\\ can include "
                        + "the launcher's access token, so keep it private");
            }
            LOGGER.info(
                    "Blanked {} account values in the process command line",
                    opened.redactedCommandLineValues());
            LOGGER.info("RTX Remix API loaded successfully");
            LOGGER.info("RTX Remix API started");
            graphicsIntegration.attach(remixApi);

            postProcessingSettings = new PostProcessingSettings(remixApi::setConfigVariable);
            
            textureManager = new BlockTextureManager(remixApi, new MinecraftBlockAtlasSource());
            chunkManager = new ChunkManager(
                    new MinecraftTerrainHost(remixApi, textureManager), renderOrigin);
            firstPersonPass = new RemixFirstPersonPass(renderOrigin, cameraPose.cameraToWorld);
            skyLightRenderer = new SkyLightRenderer(remixApi);
            lightManager = new LightManager(
                    remixApi,
                    textureManager,
                    firstPersonPass::getPendingHeldLightPosition,
                    skyLightRenderer,
                    renderOrigin);
            skyRenderer = new SkyRenderer(
                    remixApi,
                    new AtmosphericSkyGenerator(),
                    new MinecraftSkyResourceSource(),
                    renderOrigin);
            cloudCapture = new MinecraftCloudCapture(remixApi, renderOrigin);
            cloudRenderer = cloudCapture.renderer();

            particleAtlasManager = new ParticleAtlasManager(
                    remixApi, new MinecraftParticleAtlasSource());
            entityPass = new RemixEntityPass(lightManager::ownsLightThisFrame);
            entitySubmitter = new RemixEntitySubmitter(
                    remixApi,
                    particleAtlasManager,
                    new MinecraftEntityTextureSource(),
                    new MinecraftEntitySubmissionAdapter(),
                    renderOrigin);

            blockEntityPass = new RemixBlockEntityPass();
            blockDamagePass = new RemixBlockDamagePass();

            particleRenderer = new RemixParticleRenderer(remixApi, renderOrigin);
            particleCapture = new MinecraftParticleCapture(
                    this, particleAtlasManager, particleRenderer);
            weatherRenderer = new RemixWeatherRenderer();
            
            perfCamera = perfTimer.registerSection("Camera");
            perfLights = perfTimer.registerSection("Lights");
            perfChunkGen = perfTimer.registerSection("Chunk.Gen");
            perfChunkDraw = perfTimer.registerSection("Chunk.Draw");
            perfEntities = perfTimer.registerSection("Entities");
            perfSky = perfTimer.registerSection("Sky");
            perfClouds = perfTimer.registerSection("Clouds");
            perfCloudGen = perfTimer.registerSection("Cloud.Gen");
            cntEntities = perfTimer.registerCounter("Ent.Count");
            cntEntLayers = perfTimer.registerCounter("Ent.Layers");
            cntEntDraws = perfTimer.registerCounter("Ent.Draws");
            cntEntBones = perfTimer.registerCounter("Ent.Bones");
            cntEntMeshCreates = perfTimer.registerCounter("Ent.MeshCreates");
            cntCloudVisible = perfTimer.registerCounter("Cloud.Visible");
            cntCloudInstances = perfTimer.registerCounter("Cloud.Instances");
            cntCloudPaletteCreates = perfTimer.registerCounter("Cloud.PaletteCreates");
            cntCloudDraws = perfTimer.registerCounter("Cloud.Draws");
            cntCloudVertices = perfTimer.registerCounter("Cloud.Vertices");
            cntCloudTriangles = perfTimer.registerCounter("Cloud.Triangles");
            cntEntSkipped = perfTimer.registerCounter("Ent.Skipped");
            // Java 端只能控制捕获阶段，提交耗时主要来自本地调用。
            perfEntCapture = perfTimer.registerSection("Ent.Capture");
            perfEntSubmit = perfTimer.registerSection("Ent.Submit");
            // 选择视锥外的实体时，按距离从近到远保留候选者，单独计量世界遍历和堆操作。
            perfEntOffSweep = perfTimer.registerSection("Ent.OffSweep");
            cntEntOffFrustum = perfTimer.registerCounter("Ent.OffFrustum");
            cntEntOffDraws = perfTimer.registerCounter("Ent.OffDraws");
            cntEntOffReused = perfTimer.registerCounter("Ent.OffReused");
            cntEntPoolSize = perfTimer.registerCounter("Ent.PoolSize");
            // 方块实体在原版世界绘制期间就地捕获和提交，需要同时统计两部分开销。
            perfBlockEntityCapture = perfTimer.registerSection("BE.Capture");
            perfBlockEntitySubmit = perfTimer.registerSection("BE.Submit");
            perfSubmit = perfTimer.registerSection("Submit");
            cntBlockEntities = perfTimer.registerCounter("BE.Count");
            cntBlockEntityParts = perfTimer.registerCounter("BE.Parts");
            cntBlockEntityMeshCreates = perfTimer.registerCounter("BE.MeshCreates");
            perfAtlas = perfTimer.registerSection("Atlas");
            perfParticles = perfTimer.registerSection("Particles");
            cntParticles = perfTimer.registerCounter("Ptcl.Count");
            cntParticleDraws = perfTimer.registerCounter("Ptcl.MeshBuckets");
            cntParticleDynamicQuads = perfTimer.registerCounter("Ptcl.DynamicQuads");
            cntParticleNewSlots = perfTimer.registerCounter("Ptcl.NewSlots");
            cntParticleRemovedSlots = perfTimer.registerCounter("Ptcl.RemovedSlots");
            cntParticleCapacityGrows = perfTimer.registerCounter("Ptcl.CapacityGrows");
            cntParticleCapacity = perfTimer.registerCounter("Ptcl.Capacity");
            cntParticleMeshUpdates = perfTimer.registerCounter("Ptcl.MeshUpdates");
            
            assetStores = RemixAssetStores.open(remixApi);
            blockOutlinePass = new RemixBlockOutlinePass(remixApi, renderOrigin);
            rendererScene = new RendererScene(
                    assetStores,
                    textureManager,
                    chunkManager,
                    skyLightRenderer,
                    skyRenderer,
                    cloudRenderer,
                    particleAtlasManager,
                    entitySubmitter,
                    particleRenderer,
                    blockOutlinePass);
            
            // 所有随游戏状态变化的视觉效果都由配置层驱动，无法加载必要配置时终止初始化。
            if (!remixApi.isConfigLayersSupported()) {
                throw new IllegalStateException("runtime lacks the config-layer API (needs API >= 0.9.0)");
            }
            Path waterConf = gameDir.resolve("rtx-remix").resolve("mods").resolve("minecraft-logic")
                    .resolve("confs").resolve("water.conf");
            if (!Files.exists(waterConf)) {
                throw new IllegalStateException("conf payload missing (restored on the next launch): "
                        + waterConf);
            }
            ConfLayerDriver driver = new ConfLayerDriver(
                    MinecraftGameplayFrameContext.vanillaBiomeNames());
            if (!driver.acquireAll(remixApi, gameDir)) {
                throw new IllegalStateException("conf failed to acquire (see log): " + waterConf);
            }
            confLayerDriver = driver;
            LOGGER.info("Config option-layers acquired - conf-layer blending active");

            initialized = true;
            LOGGER.info("RTX Remix renderer initialized successfully!");

        } catch (RemixException e) {
            LOGGER.error("Failed to initialize RTX Remix: {} (error code: {})",
                e.getMessage(), e.getErrorCode());
            releasePartialInitialization();
            throw e;
        } catch (Exception e) {
            LOGGER.error("Failed to initialize RTX Remix", e);
            releasePartialInitialization();
            throw new RuntimeException("RTX Remix initialization failed", e);
        }
    }

    /** 初始化可能在运行时启动后才失败。按依赖关系释放已成功创建的资源。 */
    private void releasePartialInitialization() {
        initialized = false;
        try {
            shutdown();
        } catch (Exception e) {
            LOGGER.error("Error tearing down a failed RTX Remix initialization", e);
        }
    }

    private void gcAssetStores() {
        if (rendererScene != null) {
            rendererScene.collectGarbage();
        } else if (assetStores != null) {
            assetStores.collectGarbage();
        }
    }

    /** 运行时的唯一目录由解包器填充，与当前游戏目录一致。 */
    static Path runtimeDll(Path gameDir) {
        return gameDir.resolve("remix-sdk").resolve("d3d9.dll");
    }
    
    /** 更新渲染原点、处理待生效的世界资源变更，并预载渲染所需的数据。 */
    public void beginWorldRenderFrame() {
        if (!initialized) return;

        updateRenderOrigin();
        applyPendingWorldResourceChanges();
        if (MinecraftRuntime.isBlockEntitiesEnabled()) {
            preloadEntityAtlasesForCapture();
        }
    }

    /** 记录原版在本帧实际应用的视角效果，保留玩家和其他模组的设置。 */
    public void captureViewEffects(Matrix4fc effects) {
        cameraPose.captureEffects(effects);
    }

    /** 先移动渲染原点，再将相机和第一人称模型转换到同一个局部坐标系。 */
    private void updateRenderOrigin() {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.gameRenderer == null) return;

        Camera camera = client.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();
        renderOrigin.update(client.level, eye.x, eye.y, eye.z);
        cameraPose.update(eye, camera.rotation(), renderOrigin);
    }

    /** 返回 Remix 错误码，由 {@link RenderOrigin} 记录拒绝原因。 */
    private int moveRemixWorldOrigin(double x, double y, double z) {
        try {
            remixApi.setWorldOrigin(x, y, z);
            return ErrorCode.SUCCESS;
        } catch (RemixException e) {
            return e.getErrorCode();
        }
    }

    private void applyPendingWorldResourceChanges() {
        if (!pendingTextureReload) return;

        boolean recaptureTerrain = pendingTerrainRecaptureAfterTextureReload;
        pendingTextureReload = false;
        LOGGER.info("Reloading textures, materials, and terrain");
        joinInFlightParticleRenderTask();
        discardPendingParticleFrame();
        AtlasAnimationForwarder.clear();
        // 常驻网格借用了图集材质，必须先释放网格。共享场景负责维护这一顺序。
        rendererScene.reloadResources(resourceReloadHooks);
        entityAtlasPreloadPending = true;
        if (recaptureTerrain) {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.levelRenderer != null) {
                LongSet built = MinecraftRuntime.builtSections(client);
                client.levelRenderer.allChanged();
                MinecraftRuntime.recaptureTerrainForRemix(client, built);
            }
            pendingTerrainRecaptureAfterTextureReload = false;
        }
    }

    private void preloadEntityAtlasesForCapture() {
        if (textureManager == null || entitySubmitter == null) return;
        if (!entityAtlasPreloadPending && entitySubmitter.hasLiveLargeBlockEntityAtlasMaterial()) return;

        textureManager.initialize();
        if (!textureManager.isInitialized()) return;

        try (ProfileScope ignored = ProfileScope.begin("EntityAtlas.preload")) {
            entityAtlasPreloadPending = !entitySubmitter.preloadLargeBlockEntityAtlases();
        }
    }

    private final JoinBurstHold joinBurstHold = new JoinBurstHold(
            JoinBurstHold.ENABLED,
            new JoinBurstHold.Observer() {
                @Override
                public void onSettled(long elapsedMs, int frameCount, long thresholdMs) {
                    LOGGER.info(
                            "World-join burst settled after {} ms ({} consecutive frames under {} ms)",
                            elapsedMs,
                            frameCount,
                            thresholdMs);
                }

                @Override
                public void onTimedOut(long maximumSeconds) {
                    LOGGER.info(
                            "World-join burst did not settle within {} s; releasing the terrain-download screen",
                            maximumSeconds);
                }
            });

    /** 返回当前世界渲染器的入场等待状态，Remix 未渲染时返回空值。 */
    public static JoinBurstHold activeJoinBurstHold() {
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer == null || !renderer.initialized || !MinecraftRuntime.isRtxEnabled()) {
            return null;
        }
        return renderer.joinBurstHold;
    }
    private boolean renderThreadNamed;

    /** 在 Minecraft 构建相机之前推进相机路径和基准测试的帧起始状态。 */
    public void onMinecraftWorldRenderFrameStart(Minecraft client, boolean tick) {
        if (!initialized || remixApi == null || client == null) {
            return;
        }
        if (!shouldAdvanceWorldRenderFrame(tick, MinecraftRenderAccess.isGameLoadFinished(client), client.level != null)) {
            return;
        }

        cameraController.onFrameStart(client);
        benchmarkController.onFrameStart(perfTimer);
    }

    static boolean shouldAdvanceWorldRenderFrame(boolean tick, boolean finishedLoading, boolean worldLoaded) {
        return tick && finishedLoading && worldLoaded;
    }

    /** 在原版世界绘制开始时为实体打开新的捕获周期，后续遍历在原位收集实体。 */
    public void beginEntityFrame() {
        if (entityPass == null || entitySubmitter == null) {
            return;
        }
        entityPass.resetFrame();
        if (initialized && MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isEntitiesEnabled()) {
            entityPass.beginFrame(entitySubmitter);
        }
    }

    /** 在原版遍历实体的位置捕获一次，避免重复计算模型。 */
    public boolean renderEntityInPlace(Entity entity, float tickDelta) {
        if (!initialized || remixApi == null || entityPass == null || entitySubmitter == null) {
            return false;
        }
        if (!MinecraftRuntime.isRtxEnabled() || !MinecraftRuntime.isEntitiesEnabled()) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = client == null ? null : client.getEntityRenderDispatcher();
        if (dispatcher == null) {
            return false;
        }
        entityPass.beginFrame(entitySubmitter);
        entityPass.captureAndSubmit(entity, dispatcher, tickDelta, entitySubmitter);
        return true;
    }

    /** 在原版分派方块实体的位置捕获一次。 */
    public boolean renderBlockEntityInPlace(BlockEntity be,
                                            RemixBlockEntityPass.BlockEntityRenderCall call) {
        if (!initialized || remixApi == null || blockEntityPass == null || entitySubmitter == null) {
            return false;
        }
        if (!MinecraftRuntime.isRtxEnabled() || !MinecraftRuntime.isBlockEntitiesEnabled()) {
            return false;
        }
        if (EntityRenderContext.get().isActive()) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = client == null ? null : client.getEntityRenderDispatcher();
        if (dispatcher == null) {
            return false;
        }
        entitySubmitter.beginFrame();
        blockEntityPass.capture(be, call, dispatcher, entitySubmitter);
        return true;
    }

    /** 在原版绘制方块破坏裂纹的位置捕获一次。 */
    public boolean renderBlockDamageInPlace(BlockPos pos, int stage,
                                            RemixBlockDamagePass.BlockDamageRenderCall call) {
        if (!initialized || remixApi == null || blockDamagePass == null || entitySubmitter == null) {
            return false;
        }
        if (!MinecraftRuntime.isRtxEnabled() || !MinecraftRuntime.isWorldEnabled()) {
            return false;
        }
        entitySubmitter.beginFrame();
        blockDamagePass.capture(pos, stage, call, entitySubmitter);
        return true;
    }

    public void renderAndSubmitFrame() {
        if (!initialized || remixApi == null) {
            return;
        }
        frameCoordinator.render(frameHost);
    }

    private final class MinecraftFrameHost implements RendererFrameCoordinator.Host {
        @Override
        public void beginFrame() {
            frameWorld = null;
            frameCamera = null;
            frameCameraPos = null;
            frameParticleFuture = null;
            frameEntityClosed = false;
            joinBurstHold.onFrame(System.nanoTime());
            if (!renderThreadNamed) {
                RemixAPI.tracyThreadName("Render");
                renderThreadNamed = true;
            }
            perfTimer.beginFrame();
            frameProfileScope = ProfileScope.begin("renderAndSubmitFrame");
        }

        @Override
        public boolean prepareFrame() {
            Minecraft client = Minecraft.getInstance();
            frameWorld = client.level;
            return frameWorld != null && client.gameRenderer != null;
        }

        @Override
        public boolean isCaptureEnabled() {
            return MinecraftRuntime.isRtxEnabled();
        }

        @Override
        public void suspendCapture() {
            if (chunkManager != null) {
                chunkManager.hideRetainedInstances();
            }
            // 已准备的数据只属于一帧。没有世界、切换世界或停用捕获时都必须丢弃。
            discardPendingParticleFrame();
        }

        @Override
        public void publishPreparedParticles() {
            if (pendingParticleFrame != null && pendingParticleFrameWorld != frameWorld) {
                discardPendingParticleFrame();
            }
            submitPendingParticleFrame();
        }

        @Override
        public void startParticlePreparation() {
            Minecraft client = Minecraft.getInstance();
            frameCamera = client.gameRenderer.getMainCamera();
            frameTickDelta = MinecraftRenderAccess.partialTick(client, true);
            frameParticleFuture = startParticleRenderTask(
                    frameTickDelta, ProfileScope.currentFrameIndex());
        }

        @Override
        public void updateCamera() {
            perfTimer.begin(perfCamera);
            try (ProfileScope ignored = ProfileScope.begin("Camera")) {
                RemixRenderer.this.updateCamera(frameCamera, frameTickDelta);
            } finally {
                perfTimer.end(perfCamera);
            }
            frameCameraPos = frameCamera.getPosition();
        }

        @Override
        public void updateLights() {
            perfTimer.begin(perfLights);
            try (ProfileScope ignored = ProfileScope.begin("Lights")) {
                // 先移动实体光源，再绘制光源。
                lightManager.updateEntityLights(frameWorld, frameCamera, frameTickDelta);
                lightManager.updateLights(frameWorld);
            } finally {
                perfTimer.end(perfLights);
            }
        }

        @Override
        public void updateTerrain() {
            if (!MinecraftRuntime.isWorldEnabled()) {
                chunkManager.hideRetainedInstances();
                return;
            }
            try {
                chunkManager.updateVisibleChunks(
                        frameCameraPos.x,
                        frameCameraPos.y,
                        frameCameraPos.z,
                        perfTimer,
                        perfChunkGen,
                        perfChunkDraw);
            } catch (Exception exception) {
                LOGGER.error("Error updating chunks", exception);
            }
        }

        @Override
        public void captureEntities() {
            entitySubmitter.beginFrame();
            try {
                captureEntityFrame();
                if (firstPersonPass != null && firstPersonPass.hasPendingCapture()) {
                    try (ProfileScope ignored = ProfileScope.begin("FirstPersonModel")) {
                        firstPersonPass.submitPending(entitySubmitter);
                    }
                }
            } finally {
                closeEntityFrame();
                frameEntityClosed = true;
            }
            blockDamagePass.finishFrame();
        }

        @Override
        public void submitBlockOutline() {
            if (blockOutlinePass == null) {
                return;
            }
            try (ProfileScope ignored = ProfileScope.begin("BlockOutline")) {
                blockOutlinePass.submit(frameWorld);
            } catch (Exception exception) {
                LOGGER.error("Error rendering targeted-block outline", exception);
            }
        }

        @Override
        public void renderSky() {
            if (!MinecraftRuntime.isSkyEnabled()) {
                return;
            }
            perfTimer.begin(perfSky);
            try (ProfileScope ignored = ProfileScope.begin("Sky")) {
                skyRenderer.render(captureSkyFrame(
                        frameWorld, frameCameraPos, frameTickDelta));
            } catch (Exception exception) {
                LOGGER.error("Error rendering sky", exception);
            } finally {
                perfTimer.end(perfSky);
            }
        }

        @Override
        public void renderClouds() {
            if (!MinecraftRuntime.isWorldActive()) {
                try {
                    cloudRenderer.disable();
                } catch (RuntimeException exception) {
                    LOGGER.error("Failed to disable cloud rendering", exception);
                }
                return;
            }
            perfTimer.begin(perfClouds);
            try (ProfileScope scope = ProfileScope.begin("Clouds")) {
                cloudCapture.render(frameWorld, frameCameraPos, frameTickDelta);
                perfTimer.injectNanos(perfCloudGen, cloudRenderer.getLastGenerationNanos());
                perfTimer.count(cntCloudVisible, cloudRenderer.getLastCloudCount());
                perfTimer.count(cntCloudInstances, cloudRenderer.getLastInstanceCount());
                perfTimer.count(
                        cntCloudPaletteCreates,
                        cloudRenderer.getLastPaletteCreateCount());
                perfTimer.count(cntCloudDraws, cloudRenderer.getLastDrawCount());
                perfTimer.count(cntCloudVertices, cloudRenderer.getLastVertexCount());
                perfTimer.count(cntCloudTriangles, cloudRenderer.getLastTriangleCount());
                scope.drawCalls(cloudRenderer.getLastDrawCount())
                        .vertexCount(cloudRenderer.getLastVertexCount());
            } catch (Exception exception) {
                LOGGER.error("Error rendering clouds", exception);
            } finally {
                perfTimer.end(perfClouds);
            }
        }

        @Override
        public void flushAtlasAnimations() {
            if (rendererScene == null) {
                return;
            }
            perfTimer.begin(perfAtlas);
            try (ProfileScope ignored = ProfileScope.begin("Atlas")) {
                rendererScene.flushAtlasAnimations();
            } finally {
                perfTimer.end(perfAtlas);
            }
        }

        @Override
        public void submitFrame() {
            perfTimer.begin(perfSubmit);
            try (ProfileScope ignored = ProfileScope.begin("Submit")) {
                RemixRenderer.this.submitFrame();
            } finally {
                perfTimer.end(perfSubmit);
            }
        }

        @Override
        public void finishParticlePreparation() {
            // 提交后再等待工作线程，把额外开销留到帧间空隙。
            joinAndStoreParticleFrame(frameParticleFuture, frameWorld);
            frameParticleFuture = null;
        }

        @Override
        public void reportFrameFailure(Exception exception) {
            // 与自动关闭资源的语义一致，在控制流离开帧作用域之前完成清理。
            closeFrameProfileScope();
            if (exception instanceof RemixException remixException) {
                LOGGER.error(
                        "Remix error during frame render: {} (code: {})",
                        remixException.getMessage(),
                        remixException.getErrorCode(),
                        remixException);
            } else {
                LOGGER.error("Error during frame render", exception);
            }
        }

        @Override
        public void endFrame() {
            closeFrameProfileScope();
            if (!frameEntityClosed) {
                try {
                    closeEntityFrame();
                } catch (RuntimeException exception) {
                    LOGGER.error("Error closing the entity frame", exception);
                }
            }
            if (frameParticleFuture != null) {
                discardParticleRenderTask(frameParticleFuture);
            }
            flushParticleFrameTiming();
            try (ProfileScope ignored = ProfileScope.begin("gcAssetStores")) {
                gcAssetStores();
            }
            perfTimer.endFrame();
            benchmarkController.onFrameEnd(perfTimer);
            frameWorld = null;
            frameCamera = null;
            frameCameraPos = null;
            frameParticleFuture = null;
        }

        private void closeFrameProfileScope() {
            if (frameProfileScope != null) {
                try {
                    frameProfileScope.close();
                } catch (RuntimeException exception) {
                    LOGGER.error("Error closing frame profiling scope", exception);
                } finally {
                    frameProfileScope = null;
                }
            }
        }
    }

    private void captureEntityFrame() {
        if (!MinecraftRuntime.isEntitiesEnabled()) {
            return;
        }
        perfTimer.begin(perfEntities);
        try (ProfileScope scope = ProfileScope.begin("Entities")) {
            RemixEntityPass.FrameStats stats =
                    entityPass.finishFrame(
                            frameWorld,
                            frameCameraPos,
                            frameTickDelta,
                            lightManager.getFirstPersonShadowModelOffset(),
                            entitySubmitter);
            scope.entityCount(stats.entityCount())
                    .layerCount(stats.layerCount())
                    .boneCount(stats.boneCount())
                    .drawCalls(stats.drawCount())
                    .meshCreates(stats.meshCreates());
            perfTimer.count(cntEntities, stats.entityCount());
            perfTimer.count(cntEntLayers, stats.layerCount());
            perfTimer.count(cntEntBones, stats.boneCount());
            perfTimer.count(cntEntDraws, stats.drawCount());
            perfTimer.count(cntEntMeshCreates, stats.meshCreates());
            perfTimer.count(cntEntSkipped, stats.capSkipped());
            perfTimer.injectNanos(perfEntCapture, stats.captureMicros() * 1000L);
            perfTimer.injectNanos(perfEntSubmit, stats.submitMicros() * 1000L);
            perfTimer.count(cntEntOffFrustum, stats.offFrustumCount());
            perfTimer.injectNanos(perfEntOffSweep, stats.offSweepMicros() * 1000L);
            perfTimer.count(cntEntOffDraws, stats.offFrustumDraws());
            perfTimer.count(cntEntOffReused, stats.offFrustumReused());
            perfTimer.count(cntEntPoolSize, stats.poolSize());
        } catch (Exception exception) {
            LOGGER.error("Error rendering entities", exception);
        } finally {
            perfTimer.end(perfEntities);
        }
    }

    private SkyFrame captureSkyFrame(ClientLevel world, Vec3 cameraPos, float tickDelta) {
        ConfLayerDriver.WeatherStrengths weather = confLayerDriver != null
                && confLayerDriver.isActive()
                ? confLayerDriver.weatherStrengths()
                : new ConfLayerDriver.WeatherStrengths(
                        world.getRainLevel(tickDelta),
                        world.getThunderLevel(tickDelta));
        SkyFrame.Type skyType;
        switch (world.effects().skyType()) {
            case NORMAL:
                skyType = SkyFrame.Type.NORMAL;
                break;
            case END:
                skyType = SkyFrame.Type.END;
                break;
            case NONE:
                skyType = SkyFrame.Type.NONE;
                break;
            default:
                throw new IllegalStateException("Unknown Minecraft sky type");
        }
        return new SkyFrame(
                world,
                skyType,
                cameraPos.x,
                cameraPos.y,
                cameraPos.z,
                world.getTimeOfDay(tickDelta),
                world.getStarBrightness(tickDelta),
                world.getMoonPhase(),
                weather.rain(),
                weather.thunder(),
                skyLightRenderer != null ? skyLightRenderer.state() : SkyLightState.empty());
    }

    /** 回收过期实体部件并关闭方块实体的帧，趁计数器仍有效时发布统计。 */
    private void closeEntityFrame() {
        entitySubmitter.endFrame();
        RemixBlockEntityPass.FrameStats stats = blockEntityPass.finishFrame();
        if (!MinecraftRuntime.isBlockEntitiesEnabled()) {
            return;
        }
        perfTimer.count(cntBlockEntities, stats.count());
        perfTimer.count(cntBlockEntityParts, stats.parts());
        perfTimer.count(cntBlockEntityMeshCreates, stats.meshCreates());
        perfTimer.injectNanos(perfBlockEntityCapture, stats.captureMicros() * 1000L);
        perfTimer.injectNanos(perfBlockEntitySubmit, stats.submitMicros() * 1000L);
    }

    private CompletableFuture<ParticleRenderResult> startParticleRenderTask(float tickDelta, long frameIndex) {
        if (!MinecraftRuntime.isParticlesEnabled()
                || particleRenderer == null
                || particleCapture == null
                || particleAtlasManager == null) {
            return null;
        }

        if (!particleAtlasManager.isInitialized()) {
            particleAtlasManager.initialize();
        }
        if (!particleAtlasManager.isInitialized()) {
            return null;
        }

        double originX = renderOrigin.x();
        double originY = renderOrigin.y();
        double originZ = renderOrigin.z();
        CompletableFuture<ParticleRenderResult> future = CompletableFuture.supplyAsync(
                () -> renderParticlesOnWorker(tickDelta, originX, originY, originZ, frameIndex),
                particleExecutor);
        particleRenderFuture = future;
        return future;
    }

    private ParticleRenderResult renderParticlesOnWorker(
            float tickDelta, double originX, double originY, double originZ, long frameIndex) {
        RemixAPI.tracyThreadName("Particles");
        long previousFrameIndex = ProfileScope.setFrameIndexForCurrentThread(frameIndex);
        PreparedFrame preparedFrame = null;
        // 由工作线程在自己的计时作用域记录准备耗时，避免重复计入渲染线程。
        try (ProfileScope particleScope = ProfileScope.begin("Particles")) {
            preparedFrame = particleCapture.prepare(tickDelta, originX, originY, originZ);
            particleScope
                    .captureCount(preparedFrame.particleCount())
                    .drawCalls(preparedFrame.plannedDrawCount())
                    .vertexCount(preparedFrame.plannedActiveQuadCount() * 4);
            return new ParticleRenderResult(preparedFrame, null);
        } catch (Exception e) {
            if (preparedFrame != null) preparedFrame.close();
            return new ParticleRenderResult(null, e);
        } catch (Error e) {
            if (preparedFrame != null) preparedFrame.close();
            throw e;
        } finally {
            ProfileScope.restoreFrameIndexForCurrentThread(previousFrameIndex);
        }
    }

    /** 等待粒子工作线程结束并释放其数据，不发布失败帧的结果。 */
    private void discardParticleRenderTask(CompletableFuture<ParticleRenderResult> future) {
        if (future == null) {
            return;
        }

        try {
            ParticleRenderResult result = future.join();
            PreparedFrame preparedFrame = result.preparedFrame();
            if (preparedFrame != null) {
                preparedFrame.close();
            }
            if (result.error() != null) {
                LOGGER.error("Error rendering particles", result.error());
            }
        } catch (CompletionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            LOGGER.error("Error rendering particles", cause);
        } finally {
            if (particleRenderFuture == future) {
                particleRenderFuture = null;
            }
        }
    }

    /** 无阻塞地提交上次渲染已准备好的粒子数据。 */
    private void submitPendingParticleFrame() {
        PreparedFrame frame = pendingParticleFrame;
        pendingParticleFrame = null;
        if (frame == null) return;

        long submitStart = System.nanoTime();
        try (ProfileScope scope = ProfileScope.begin("Particles.Submit")) {
            particleRenderer.submit(frame);
            scope.captureCount(particleRenderer.getLastParticleCount())
                 .drawCalls(particleRenderer.getLastDrawCount())
                 .vertexCount(particleRenderer.getLastActiveQuadCount() * 4);
            recordParticleCounters();
        } catch (Exception e) {
            LOGGER.error("Error submitting particles", e);
        } finally {
            frame.close();
            particleNanosThisFrame += System.nanoTime() - submitStart;
        }
    }

    /** 提交本帧后等待粒子工作线程，保留结果供下一帧使用。 */
    private void joinAndStoreParticleFrame(CompletableFuture<ParticleRenderResult> future,
                                           ClientLevel preparedFor) {
        if (future == null) return;
        try {
            long waitStart = System.nanoTime();
            ParticleRenderResult result = future.join();
            particleNanosThisFrame += System.nanoTime() - waitStart;

            if (result.error() != null) {
                LOGGER.error("Error rendering particles", result.error());
            } else {
                pendingParticleFrame = result.preparedFrame();
                pendingParticleFrameWorld = preparedFor;
            }
        } catch (CompletionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            LOGGER.error("Error rendering particles", cause);
        } finally {
            if (particleRenderFuture == future) particleRenderFuture = null;
        }
    }

    /** 把本帧粒子总耗时作为一个样本写入，同一计时器重复写入会覆盖先前数值。 */
    private void flushParticleFrameTiming() {
        perfTimer.injectNanos(perfParticles, particleNanosThisFrame);
        particleNanosThisFrame = 0L;
    }

    /** 释放待提交的粒子帧，不进行绘制。用于清理和世界切换。 */
    private void discardPendingParticleFrame() {
        PreparedFrame frame = pendingParticleFrame;
        pendingParticleFrame = null;
        pendingParticleFrameWorld = null;
        if (frame != null) frame.close();
    }

    private void joinInFlightParticleRenderTask() {
        CompletableFuture<ParticleRenderResult> future = particleRenderFuture;
        if (future != null) {
            discardParticleRenderTask(future);
        }
    }

    private void recordParticleCounters() {
        perfTimer.count(cntParticles, particleRenderer.getLastParticleCount());
        perfTimer.count(cntParticleDraws, particleRenderer.getLastDrawCount());
        perfTimer.count(cntParticleDynamicQuads, particleRenderer.getLastActiveQuadCount());
        perfTimer.count(cntParticleNewSlots, particleRenderer.getLastNewSlotCount());
        perfTimer.count(cntParticleRemovedSlots, particleRenderer.getLastRemovedSlotCount());
        perfTimer.count(cntParticleCapacityGrows, particleRenderer.getLastCapacityGrowCount());
        perfTimer.count(cntParticleCapacity, particleRenderer.getLastCapacityCount());
        perfTimer.count(cntParticleMeshUpdates, particleRenderer.getLastMeshUpdateCount());
    }

    /** 两个字段中只有一个有效。若准备失败，对应帧已经关闭。 */
    private record ParticleRenderResult(
            PreparedFrame preparedFrame,
            Exception error) {}

    public void onMinecraftRenderFrameEnd(long fullFrameNanos) {
        if (!initialized || benchmarkController == null) {
            return;
        }
        benchmarkController.onMinecraftRenderFrameEnd(fullFrameNanos, perfTimer);
    }

    /** 从 Minecraft 相机更新 Remix 的相机参数。 */
    private void updateCamera(Camera camera, float tickDelta) {
        try {
            Vec3 pos = camera.getPosition();
            var pose = cameraPose.cameraToWorld;
            Minecraft client = Minecraft.getInstance();
            float worldFov = (float) client.gameRenderer.getFov(camera, tickDelta, true);
            int width = client.getWindow().getWidth();
            int height = client.getWindow().getHeight();
            float aspect = (float) width / (float) height;
            if (weatherRenderer != null) {
                weatherRenderer.updateCamera(
                        camera,
                        worldFov,
                        aspect);
            }
    
            CameraInfoParameterizedEXT worldCameraParams = CameraInfoParameterizedEXT.builder()
                .position(pose.get(0, 3), pose.get(1, 3), pose.get(2, 3))
                .forward(-pose.get(0, 2), -pose.get(1, 2), -pose.get(2, 2))
                .up(pose.get(0, 1), pose.get(1, 1), pose.get(2, 1))
                .right(pose.get(0, 0), pose.get(1, 0), pose.get(2, 0))
                .fovYInDegrees(worldFov)
                .aspect(aspect)
                .nearPlane(0.05f)
                .farPlane(1000.0f)
                .build();
    
            CameraInfo worldCameraInfo = CameraInfo.builder()
                .type(CameraType.WORLD)
                .parameterizedExt(worldCameraParams)
                .build();
    
            CameraInfo viewModelCameraInfo = CameraInfo.builder()
                .type(CameraType.VIEW_MODEL)
                // 手部视场角已应用到第一人称骨骼。传入精确的世界相机后，透视校正矩阵保持为单位矩阵，同时保留逐帧模型变换和历史记录。
                .parameterizedExt(worldCameraParams)
                .build();
    
            remixApi.setupCamera(worldCameraInfo);
            remixApi.setupCamera(viewModelCameraInfo);
            float viewDistanceStrength = viewDistanceFade.layerStrength(ClientViewDistance.chunks());
            updateCameraMedium(camera, pos, viewDistanceStrength, tickDelta);
        } catch (RemixException e) {
            LOGGER.error("Error updating camera: {} (code: {})", e.getMessage(), e.getErrorCode());
        } catch (Exception e) {
            LOGGER.error("Error updating camera", e);
        }
    }

    ViewDistanceFade getViewDistanceFade() {
        return viewDistanceFade;
    }

    public boolean isViewDistanceFadeAuto() {
        return viewDistanceFade.isAuto();
    }

    public void setViewDistanceFadeAuto(boolean auto) {
        viewDistanceFade.setAuto(auto);
        syncViewDistanceFade();
    }

    /** 重新计算视距命令和设置界面显示的渐隐区间，使视距变更立即反映到读数中。 */
    private void syncViewDistanceFade() {
        if (!initialized) {
            return;
        }
        viewDistanceFade.layerStrength(ClientViewDistance.chunks());
    }

    private void updateCameraMedium(Camera camera, Vec3 cameraPos, float viewDistanceStrength, float tickDelta) {
        try {
            Minecraft client = Minecraft.getInstance();
            ClientLevel world = client != null ? client.level : null;
    
            // 在材质就绪检查之前读取浸没状态，确保配置驱动器在最初几帧就能获得数据。
            boolean underwater = camera.getFluidInCamera() == FogType.WATER;
            long materialHandle = 0;
            if (underwater && textureManager != null) {
                RemixMaterial cameraMediumMaterial = textureManager.getWaterCameraMediumMaterial();
                if (cameraMediumMaterial != null && !cameraMediumMaterial.isDeleted()) {
                    materialHandle = cameraMediumMaterial.getHandle();
                }
            }
    
            remixApi.setCameraMediumMaterial(materialHandle);
            // 体积效果与视距渐隐都由配置层管理，驱动器未启用时不能继续套用旧状态。
            if (confLayerDriver != null && confLayerDriver.isActive() && world != null) {
                confLayerDriver.update(
                        gameplayFrameContext.update(
                                world,
                                cameraPos,
                                underwater,
                                viewDistanceStrength,
                                tickDelta),
                        zoneRegistry);
            }
            if (materialHandle != lastCameraMediumHandle) {
                LOGGER.info("Camera medium updated: {}", materialHandle != 0 ? "water" : "clear");
                lastCameraMediumHandle = materialHandle;
            }
        } catch (RemixException e) {
            LOGGER.error("Error updating camera medium: {} (code: {})", e.getMessage(), e.getErrorCode());
        } catch (Exception e) {
            LOGGER.error("Error updating camera medium", e);
        }
    }
    
    private void submitFrame() {
        rendererSession.submit();
    }
    
    /** 渲染器初始化期间由 Remix 持有交换链并接替 GLFW 交换缓冲区。即使复制失败也需尝试提交，否则窗口会停在上一帧。 */
    public void presentHostFrame() {
        if (!FAULT_IN_REMIX_CALL.isEmpty() && presentedFrames == FAULT_IN_REMIX_CALL_FRAME) {
            faultInRemixCall();
        }
        if (graphicsIntegration.present(rendererSession)) {
            presentedFrames++;
        }
    }

    private void faultInRemixCall() {
        boolean insideJvm = FAULT_IN_REMIX_CALL.equals("jvm");
        if (!insideJvm && !FAULT_IN_REMIX_CALL.equals("runtime")) {
            LOGGER.warn("Ignoring rtxremix.debug.faultInRemixCall={}: expected runtime or jvm",
                    FAULT_IN_REMIX_CALL);
            return;
        }
        LOGGER.warn("Crashing inside a Remix call ({}), as rtxremix.debug.faultInRemixCall asks",
                FAULT_IN_REMIX_CALL);
        try {
            remixApi.faultInRemixCall(insideJvm);
        } catch (RemixException e) {
            LOGGER.error("Could not crash inside a Remix call: {} (code: {})", e.getMessage(), e.getErrorCode());
        }
    }

    /** 返回本帧 Remix 输出所在的宿主纹理，没有可用纹理时返回零。 */
    public int acquireHostOutputTexture() {
        return graphicsIntegration.acquireOutputTexture();
    }

    /** 宿主持有图形状态时合成额外的绘制结果。 */
    public void compositeHostOutput(int colorTexture) {
        compositeColorTexture = colorTexture;
        graphicsIntegration.compositeOutput(
                colorTexture, additionalHostPasses);
    }

    private void renderAdditionalHostPasses() {
        if (weatherRenderer == null) {
            return;
        }
        try (ProfileScope weatherScope = ProfileScope.begin("Weather")) {
            weatherRenderer.render(
                    compositeColorTexture, graphicsIntegration.depthTexture());
            weatherScope
                    .drawCalls(weatherRenderer.getLastDrawCount())
                    .vertexCount(weatherRenderer.getLastQuadCount() * 4);
        }
    }

    /** 将清理任务提交给客户端执行器，确保它在旧世界拆除时运行，避免误清理新世界。 */
    public void clearWorld() {
        LOGGER.info("World clear requested (will execute on render thread)");
        Minecraft.getInstance().execute(() -> {
            if (initialized) {
                doClearWorld();
            }
        });
    }

    /** 申请在下一次世界绘制开始时完整重建纹理和材质。 */
    public void requestTextureReload() {
        if (initialized) pendingTextureReload = true;
    }

    /** 请求重载材质，随后对已加载地形完整捕获一次。 */
    public void requestMaterialSettingsReload() {
        if (!initialized) return;
        pendingTerrainRecaptureAfterTextureReload = true;
        pendingTextureReload = true;
    }

    /** 原版世界绘制开始时丢弃先前的方块轮廓。 */
    public void beginBlockOutlineFrame() {
        if (blockOutlinePass != null) {
            blockOutlinePass.beginFrame();
        }
    }

    /** 捕获原版目标方块轮廓，留到同一帧稍后提交给 Remix。 */
    public RemixBlockOutlinePass getBlockOutlinePass() {
        return blockOutlinePass;
    }
    
    /** 清除当前世界特有的网格、材质与光源，保留运行时用于下一个世界。 */
    private void doClearWorld() {
        LOGGER.info("Clearing world resources...");
        joinInFlightParticleRenderTask();
        discardPendingParticleFrame();
        renderOrigin.reset();

        if (lightManager != null) {
            lightManager.clear();
        }
        entityAtlasPreloadPending = true;
        if (firstPersonPass != null) {
            firstPersonPass.clearPending();
        }
        if (weatherRenderer != null) {
            weatherRenderer.cleanup();
        }
        sceneForTeardown().clearWorld();
        LOGGER.info("World resources cleared");
    }
    
    /** 关闭渲染器。 */
    public void shutdown() {
        if (shutdown) {
            return;
        }
        shutdown = true;
        LOGGER.info("Shutting down RTX Remix renderer...");

        initialized = false;
        pendingTextureReload = false;
        pendingTerrainRecaptureAfterTextureReload = false;

        // 停用纹理补丁转发，防止精灵上传钩子继续向已弃用的队列追加记录。
        AtlasAnimationForwarder.clear();

        joinInFlightParticleRenderTask();
        discardPendingParticleFrame();
        shutdownParticleExecutor();
        doClearWorld();

        // 配置层必须在 Remix API 关闭之前释放。
        if (confLayerDriver != null) {
            confLayerDriver.releaseAll();
            confLayerDriver = null;
        }

        particleCapture = null;
        if (weatherRenderer != null) {
            weatherRenderer.cleanup();
            weatherRenderer = null;
        }
        if (firstPersonPass != null) {
            firstPersonPass.close();
            firstPersonPass = null;
        }
        if (rendererScene != null) {
            rendererScene.close();
            rendererScene = null;
        } else {
            sceneForTeardown().close();
        }
        skyRenderer = null;
        skyLightRenderer = null;
        chunkManager = null;
        entitySubmitter = null;
        particleRenderer = null;
        particleAtlasManager = null;
        textureManager = null;
        blockOutlinePass = null;
        assetStores = null;

        graphicsIntegration.close();

        LOGGER.info("RTX Remix native runtime shutdown deferred until Minecraft window close");
        LOGGER.info("RTX Remix renderer shut down");
    }

    private RendererScene sceneForTeardown() {
        return rendererScene != null
                ? rendererScene
                : RendererScene.partiallyInitialized(
                        assetStores,
                        textureManager,
                        chunkManager,
                        skyLightRenderer,
                        skyRenderer,
                        cloudRenderer,
                        particleAtlasManager,
                        entitySubmitter,
                        particleRenderer,
                        blockOutlinePass);
    }

    /** Minecraft 销毁 GLFW 窗口后，完成本地运行时的关闭操作。 */
    public void shutdownNativeRuntime() {
        shutdownRemixApi();
    }

    private void shutdownRemixApi() {
        if (remixApi != null) {
            try {
                rendererSession.shutdown();
            } catch (Exception e) {
                LOGGER.error("Error during Remix shutdown", e);
            }
            remixApi = null;
            rendererSession = null;
            LOGGER.info("RTX Remix native runtime shut down");
        }
    }

    private void shutdownParticleExecutor() {
        particleExecutor.shutdown();
        try {
            if (!particleExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                particleExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            particleExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
    
    public boolean isInitialized() {
        return initialized;
    }
    
    public RemixAPI getRemixApi() {
        return remixApi;
    }
    
    public ChunkManager getChunkManager() {
        return rendererScene != null ? rendererScene.terrain() : chunkManager;
    }

    public ZoneRegistry getZoneRegistry() {
        return zoneRegistry;
    }

    /** 初始化前和关闭后为空。重载失败时驱动器可能仍存在但已停用，下次成功重载后重新启用。 */
    public ConfLayerDriver getConfLayerDriver() {
        return confLayerDriver;
    }

    public LightManager getLightManager() {
        return lightManager;
    }

    public BlockTextureManager getTextureManager() {
        return rendererScene != null ? rendererScene.blockTextures() : textureManager;
    }

    public RemixWeatherRenderer getWeatherRenderer() {
        return weatherRenderer;
    }
    
    public PerformanceTimer getPerfTimer() {
        return perfTimer;
    }

    public BenchmarkController getBenchmarkController() {
        return benchmarkController;
    }

    public CameraController getCameraController() {
        return cameraController;
    }

    public SkyRenderer getSkyRenderer() {
        return rendererScene != null ? rendererScene.sky() : skyRenderer;
    }

    public CloudRenderer getCloudRenderer() {
        return rendererScene != null ? rendererScene.clouds() : cloudRenderer;
    }

    public PostProcessingSettings getPostProcessingSettings() {
        return postProcessingSettings;
    }

    public RemixEntityPass getEntityPass() {
        return entityPass;
    }

    public void captureFirstPersonModel(
            ItemInHandRenderer heldItemRenderer,
            float tickDelta,
            PoseStack matrices,
            LocalPlayer player,
            int light) {
        if (firstPersonPass != null && initialized && MinecraftRuntime.isRtxEnabled()) {
            firstPersonPass.capture(heldItemRenderer, tickDelta, matrices, player, light);
        }
    }
}
