/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.mojang.blaze3d.platform.NativeImage;
import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.CameraType;
import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.core.CrashReportTags;
import com.nvidia.rtxremix.core.HostGraphicsIntegration;
import com.nvidia.rtxremix.core.LauncherAccountOptions;
import com.nvidia.rtxremix.core.RemixAssetStores;
import com.nvidia.rtxremix.core.RemixRendererSession;
import com.nvidia.rtxremix.core.RendererFrameCoordinator;
import com.nvidia.rtxremix.core.RuntimeHome;
import com.nvidia.rtxremix.minecraft.cloud.CloudRenderer;
import com.nvidia.rtxremix.minecraft.entity.EntityCapture26;
import com.nvidia.rtxremix.minecraft.entity.RemixBlockOutlinePass;
import com.nvidia.rtxremix.minecraft.entity.RemixBlockOutlinePass.OutlineEdge;
import com.nvidia.rtxremix.minecraft.input.RemixOverlayInput;
import com.nvidia.rtxremix.minecraft.logic.BiomeProfiles26;
import com.nvidia.rtxremix.minecraft.logic.ConfLayerDriver;
import com.nvidia.rtxremix.minecraft.logic.ViewDistanceFade;
import com.nvidia.rtxremix.minecraft.logic.ZoneRegistry;
import com.nvidia.rtxremix.minecraft.particle.ParticleCapture26;
import com.nvidia.rtxremix.minecraft.sky.AtmosphericSkyGenerator;
import com.nvidia.rtxremix.minecraft.sky.MinecraftSkyResourceSource;
import com.nvidia.rtxremix.minecraft.sky.SkyFrame;
import com.nvidia.rtxremix.minecraft.sky.SkyLightRenderer;
import com.nvidia.rtxremix.minecraft.sky.SkyRenderer;
import com.nvidia.rtxremix.minecraft.terrain.TerrainCapture26;
import com.nvidia.rtxremix.minecraft.texture.AtlasAnimationForwarder;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.texture.MinecraftBlockAtlasSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.level.storage.LevelResource;
import org.joml.Matrix4fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** 26.4.1 的宿主帧适配器。只在渲染线程读取世界，先更新原点，再捕获与提交场景。 */
final class RemixRenderer implements RendererFrameCoordinator.Host, ConfLayerDriver.FrameContext, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(RemixRenderer.class);
    private final HostGraphicsIntegration graphics;
    private final RendererFrameCoordinator coordinator = new RendererFrameCoordinator();
    private final RenderOrigin origin = new RenderOrigin(this::move);
    private final ZoneRegistry zones = new ZoneRegistry();
    private final ViewDistanceFade viewDistance = new ViewDistanceFade();
    private final MinecraftBlockAtlasSource atlas = new MinecraftBlockAtlasSource();
    final WorldCameraPose cameraPose = new WorldCameraPose();
    private RemixRendererSession session;
    private RemixAPI api;
    private RemixAssetStores stores;
    private BlockTextureManager textures;
    private SkyLightRenderer lights;
    private SkyRenderer sky;
    private CloudRenderer clouds;
    private ConfLayerDriver layers;
    private TerrainCapture26 terrain;
    private EntityCapture26 entities;
    private ParticleCapture26 particles;
    private RemixBlockOutlinePass outline;
    private final ArrayList<OutlineEdge> edges = new ArrayList<>();
    private ClientLevel level;
    private LevelRenderState frame;
    private long epoch;
    private long frames;
    private long medium = -1L;
    private boolean closed;
    private float fov;
    private float aspect;
    private float angle;
    private float rain;
    private float thunder;
    private boolean rendered;

    RemixRenderer(HostGraphicsIntegration graphics) {
        this.graphics = graphics;
    }

    void open(Path home, String version, String loader) {
        var startup = graphics.prepareStartup();
        Path runtime = home.resolve("remix-sdk/d3d9.dll");
        if (!Files.isRegularFile(runtime)) throw new IllegalStateException("找不到 RTX Remix 运行时");
        String dll = runtime.toAbsolutePath().toString();
        var paths = RuntimeHome.resolve(home, Path.of(RemixAPI.processWorkingDirectory(dll)), System::getenv);
        for (String warning : paths.warnings()) LOG.warn(warning);
        var config = new LinkedHashMap<String, String>();
        config.put(CrashReportTags.OPTION, CrashReportTags.optionValue(version, "26.4.1", loader));
        config.putAll(RemixRendererSession.parseConfigOverrides(System.getenv("RTXREMIX_EXTRA_RTXCONF")));
        var result = RemixRendererSession.open(dll, paths, startup, LauncherAccountOptions.ALL, config);
        session = result.session();
        api = session.api();
        if (!result.crashDirectorySet()) LOG.warn("未能设置原生崩溃报告目录");
        stores = RemixAssetStores.open(api);
        graphics.attach(api);
        textures = new BlockTextureManager(api, atlas);
        textures.initialize();
        if (!textures.isInitialized()) throw new IllegalStateException("无法初始化地形材质");
        terrain = new TerrainCapture26(api, origin, textures);
        lights = new SkyLightRenderer(api);
        sky = new SkyRenderer(api, new AtmosphericSkyGenerator(), new MinecraftSkyResourceSource(home), origin);
        clouds = new CloudRenderer(api, RemixRenderer::loadCloudMask, origin);
        entities = new EntityCapture26(api, origin, textures);
        particles = new ParticleCapture26(api, origin);
        outline = new RemixBlockOutlinePass(api, origin);
        layers = new ConfLayerDriver(BiomeProfiles26.names());
        if (!layers.acquireAll(api, home)) throw new IllegalStateException("无法加载场景配置层");
    }

    private int move(double x, double y, double z) {
        try {
            api.setWorldOrigin(x, y, z);
            return ErrorCode.SUCCESS;
        } catch (RemixException e) {
            return e.getErrorCode();
        }
    }

    boolean beginWorld(Minecraft client) {
        RemixOverlayInput.follow(client, api);
        if (session.isSubmitted()) return false;
        if (level != client.level) {
            leave();
            level = client.level;
            epoch++;
            var server = client.getSingleplayerServer();
            if (server != null) layers.onWorldJoin(server.getWorldPath(LevelResource.ROOT));
        }
        if (atlas.changed()) {
            // 资源重载可能重新排布图集，不能让旧 UV 的网格引用新材质。
            terrain.clear();
            entities.clear();
            particles.clear();
            api.setCameraMediumMaterial(0);
            medium = -1L;
            AtlasAnimationForwarder.clear();
            textures.reload();
            if (!textures.isInitialized()) throw new IllegalStateException("方块图集重载失败");
            sky.reloadResources();
            clouds.cleanup();
        }
        frame = client.gameRenderer.gameRenderState().levelRenderState;
        var camera = frame.cameraRenderState;
        if (!camera.initialized) return false;
        origin.update(level, camera.pos.x, camera.pos.y, camera.pos.z);
        cameraPose.update(camera.pos, camera.orientation, origin);
        entities.begin();
        particles.begin(frame);
        return true;
    }

    void cameraEffects(Matrix4fc effects) {
        cameraPose.captureEffects(effects);
        cameraPose.update(frame.cameraRenderState.pos, frame.cameraRenderState.orientation, origin);
    }

    void render(GameRenderer renderer) {
        fov = renderer.mainCamera().getFov();
        aspect = renderer.mainRenderTarget().width / (float) Math.max(1, renderer.mainRenderTarget().height);
        coordinator.render(this);
        if (rendered) {
            int color = graphics.acquireOutputTexture();
            if (color != 0) graphics.compositeOutput(color, () -> {});
        }
    }

    @Override public void beginFrame() { rendered = false; }
    @Override public boolean prepareFrame() { return frame != null && frame.cameraRenderState.initialized; }
    @Override public boolean isCaptureEnabled() { return !closed && level != null; }
    @Override public void suspendCapture() { leave(); }

    @Override
    public void updateCamera() {
        var p = cameraPose.cameraToWorld;
        var params = CameraInfoParameterizedEXT.builder()
                .position(p.get(0, 3), p.get(1, 3), p.get(2, 3))
                .forward(-p.get(0, 2), -p.get(1, 2), -p.get(2, 2))
                .up(p.get(0, 1), p.get(1, 1), p.get(2, 1))
                .right(p.get(0, 0), p.get(1, 0), p.get(2, 0))
                .fovYInDegrees(fov).aspect(aspect).nearPlane(0.05f)
                .farPlane(Math.max(1000f, frame.cameraRenderState.depthFar)).build();
        api.setupCamera(CameraInfo.builder().type(CameraType.WORLD).parameterizedExt(params).build());
        api.setupCamera(CameraInfo.builder().type(CameraType.VIEW_MODEL).parameterizedExt(params).build());
        var water = underwater() ? textures.getWaterCameraMediumMaterial() : null;
        long desired = water == null ? 0L : water.getHandle();
        if (desired != medium) {
            api.setCameraMediumMaterial(desired);
            medium = desired;
        }
        angle = frame.skyRenderState.sunAngle / (float) (2.0 * Math.PI);
        rain = level.getRainLevel(frame.worldPartialTicks);
        thunder = level.getThunderLevel(frame.worldPartialTicks);
        layers.update(this, zones);
    }

    @Override
    public void updateLights() {
        lights.update(overworld(), angle, rain, thunder);
        lights.draw();
    }

    @Override public void updateTerrain() { terrain.render(level, cameraX(), cameraY(), cameraZ()); }
    @Override public void captureEntities() { entities.submit(); }

    @Override
    public void renderSky() {
        var state = frame.skyRenderState;
        var type = switch (state.skybox) {
            case OVERWORLD -> SkyFrame.Type.NORMAL;
            case END -> SkyFrame.Type.END;
            case NONE -> SkyFrame.Type.NONE;
        };
        sky.render(new SkyFrame(level, type, cameraX(), cameraY(), cameraZ(), angle,
                state.starBrightness, state.moonPhase.index(), rain, thunder, lights.state()));
    }

    @Override
    public void renderClouds() {
        int rgb = frame.cloudColor;
        double time = frame.gameTime + (double) frame.worldPartialTicks;
        clouds.render(epoch, overworld() && (rgb >>> 24) != 0 && Float.isFinite(frame.cloudHeight),
                frame.cloudHeight, ((rgb >>> 16) & 255) / 255.0, ((rgb >>> 8) & 255) / 255.0,
                (rgb & 255) / 255.0, cameraX(), cameraZ(), time, time);
    }

    private static CloudRenderer.VanillaCloudMask loadCloudMask() throws IOException {
        var id = Identifier.withDefaultNamespace("textures/environment/clouds.png");
        try (var stream = Minecraft.getInstance().getResourceManager().open(id);
             var image = NativeImage.read(stream)) {
            int w = image.getWidth(), h = image.getHeight();
            boolean[] data = new boolean[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) data[y * w + x] = (image.getPixel(x, y) >>> 24) >= 128;
            }
            return new CloudRenderer.VanillaCloudMask(w, h, data);
        }
    }

    @Override
    public void flushAtlasAnimations() {
        atlas.queueAnimations();
        textures.flushAnimationPatches();
    }

    @Override
    public void submitFrame() {
        session.submit();
        rendered = terrain.retainedPages() > 0;
        if (rendered && ++frames == 1) {
            LOG.info("RTX Remix 已提交首个含地形的世界帧，区块 {}，常驻地形页 {}",
                    terrain.loadedChunks(), terrain.retainedPages());
        }
    }

    @Override public void endFrame() { stores.collectGarbage(); }
    @Override public void reportFrameFailure(Exception e) { throw new IllegalStateException("场景提交失败", e); }
    @Override public void publishPreparedParticles() { particles.submit(); }
    @Override public void startParticlePreparation() {}
    @Override public void finishParticlePreparation() {}
    @Override
    public void submitBlockOutline() {
        outline.beginFrame();
        var selected = frame.blockOutlineRenderState;
        if (selected != null && !selected.shape().isEmpty() && !Minecraft.getInstance().gui.hud.isHidden()) {
            var pos = selected.pos();
            double dx = pos.getX() - cameraX(), dy = pos.getY() - cameraY(), dz = pos.getZ() - cameraZ();
            edges.clear();
            selected.shape().forAllEdges((x0, y0, z0, x1, y1, z1) ->
                    edges.add(new OutlineEdge(x0 + dx, y0 + dy, z0 + dz, x1 + dx, y1 + dy, z1 + dz)));
            if (!edges.isEmpty()) {
                outline.capture(level, cameraX(), cameraY(), cameraZ(), Math.tan(Math.toRadians(fov * 0.5)),
                        selected.highContrast() ? 4.0 : 2.0, Minecraft.getInstance().getWindow().getHeight(), edges);
            }
        }
        outline.submit(level);
    }

    boolean present() { return graphics.present(session); }

    String status() {
        return " · 区块 " + terrain.loadedChunks() + " · 地形页 " + terrain.retainedPages()
                + " · 实体绘制 " + entities.lastDrawCount() + " · 含地形的光追帧 " + frames;
    }

    @Override public boolean underwater() { return frame.cameraRenderState.fogType == FogType.WATER; }
    @Override public boolean overworld() { return Level.OVERWORLD.equals(level.dimension()); }
    @Override public long timeOfDay() { return level.getOverworldClockTime(); }
    @Override public String biomePath() {
        var key = level.getBiome(frame.cameraRenderState.blockPos).unwrapKey().orElse(null);
        return BiomeProfiles26.path(key);
    }
    @Override public float viewDistanceStrength() {
        // 配置层的最高强度只适用于两区块，按客户端与服务器共同允许的有效视距混合。
        return viewDistance.layerStrength(Minecraft.getInstance().options.getEffectiveRenderDistance());
    }
    @Override public double cameraX() { return frame.cameraRenderState.pos.x; }
    @Override public double cameraY() { return frame.cameraRenderState.pos.y; }
    @Override public double cameraZ() { return frame.cameraRenderState.pos.z; }
    @Override public float rainGradient() { return rain; }
    @Override public float thunderGradient() { return thunder; }

    void leave() {
        if (level == null) return;
        level = null;
        frame = null;
        terrain.clear();
        entities.clear();
        particles.clear();
        outline.clear();
        lights.clear();
        sky.cleanup();
        clouds.cleanup();
        layers.onWorldLeave();
        zones.clear();
        origin.reset();
        api.setCameraMediumMaterial(0);
        medium = 0L;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        AtlasAnimationForwarder.clear();
        if (outline != null) release(outline::close);
        if (terrain != null) release(terrain::close);
        if (entities != null) release(entities::close);
        if (particles != null) release(particles::close);
        if (clouds != null) release(clouds::cleanup);
        if (sky != null) release(sky::shutdown);
        if (lights != null) release(lights::close);
        if (layers != null) release(layers::releaseAll);
        if (textures != null) release(textures::cleanup);
        if (stores != null) release(stores::close);
        release(graphics::close);
        // 运行时仍持有 Windows 窗口过程。SDL 销毁窗口后才能卸载运行时。
    }

    RemixRendererSession detachSession() {
        RemixRendererSession current = session;
        session = null;
        return current;
    }

    private static void release(Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException | LinkageError failure) {
            LOG.warn("释放场景资源时出现异常", failure);
        }
    }
}
