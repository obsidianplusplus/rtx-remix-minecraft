/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.light;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.mojang.math.Transformation;
import com.nvidia.rtxremix.Float3D;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDiskEXT;
import com.nvidia.rtxremix.LightInfoLightShaping;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconPose;
import com.nvidia.rtxremix.minecraft.block.SpotLightBlock;
import com.nvidia.rtxremix.minecraft.entity.CopperBeaconAnimationClock;
import com.nvidia.rtxremix.minecraft.entity.RemixFirstPersonPass;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.sky.SkyLightRenderer;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

/** 管理实体光源和天空平行光。只在渲染线程创建、更新和提交光源，地形光源由区块系统处理。 */
public class LightManager {
    @FunctionalInterface
    public interface HeldLightPositionSource {
        Vec3 position(EquipmentSlot slot);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(LightManager.class);

    private static final float RULELESS_ITEM_RADIANCE_PER_LIGHT_LEVEL = 5.0f;
    private static final float ENTITY_LIGHT_RADIUS = 0.1f;
    private static final float HELD_LIGHT_FORWARD_OFFSET = 0.35f;
    private static final float HELD_LIGHT_SIDE_OFFSET = 0.38f;
    private static final float HELD_LIGHT_HEIGHT_OFFSET = 0.88f;
    private static final BlockPos ITEM_LIGHT_RULE_POS = BlockPos.ZERO;
    private static final float[] ITEM_LIGHT_RULE_CENTROID = {0.5f, 0.5f, 0.5f};
    /** 展示实体信标的发光半径下限，防止模型缩得过小时光源退化。 */
    private static final float MIN_DISPLAY_BEACON_RADIUS = 0.01f;
    /** 低于该阈值时，展示实体变换中的某一轴已接近零，无法可靠计算朝向。 */
    private static final float MIN_BEAM_LENGTH_SQ = 1.0e-12f;
    private final RemixAPI remixApi;
    private final BlockTextureManager textures;
    private final HeldLightPositionSource heldLightPositions;
    private final SkyLightRenderer skyLights;
    private final RenderOrigin renderOrigin;

    private final RetainedLightRegistry<EntityLightKey> entityLights =
            RetainedLightRegistry.equalityKeys();
    private final RetainedLightRegistry<CopperBeaconBlockEntity> placedBeaconLights =
            RetainedLightRegistry.identityKeys();
    /** 记录本帧已经申请光源的实体，供补采流程查询。 */
    private final IntOpenHashSet lightOwnerIds = new IntOpenHashSet();
    private final HeldLightPlacement heldLightPlacement = new HeldLightPlacement();
    private final FirstPersonShadowModelPlacement shadowModelPlacement =
            new FirstPersonShadowModelPlacement();
    // 展示实体信标的变换暂存区，仅渲染线程使用。
    private final Quaternionf scratchBillboard = new Quaternionf();
    private final Vector3f scratchLens = new Vector3f();
    private final Vector3f scratchBeam = new Vector3f();
    private final Vector3f scratchDiskX = new Vector3f();
    private final Vector3f scratchDiskY = new Vector3f();
    private final CopperBeaconPose.Pose scratchPlacedBeaconPose =
            new CopperBeaconPose.Pose();
    private final CopperBeaconPose.Pose scratchDisplayBeaconPose =
            new CopperBeaconPose.Pose();
    private Vec3 firstPersonShadowModelOffset = Vec3.ZERO;
    private long lastEntityLightUpdateNanos;

    public LightManager(
            RemixAPI remixApi,
            BlockTextureManager textures,
            HeldLightPositionSource heldLightPositions,
            SkyLightRenderer skyLights,
            RenderOrigin renderOrigin) {
        this.remixApi = Objects.requireNonNull(remixApi, "remixApi");
        this.textures = Objects.requireNonNull(textures, "textures");
        this.heldLightPositions = Objects.requireNonNull(
                heldLightPositions, "heldLightPositions");
        this.skyLights = Objects.requireNonNull(skyLights, "skyLights");
        this.renderOrigin = Objects.requireNonNull(renderOrigin, "renderOrigin");
        LOGGER.info("Light manager initialized");
    }

    public Vec3 getFirstPersonShadowModelOffset() {
        return firstPersonShadowModelOffset;
    }

    // 逐帧光照提交。

    /** 更新天空光并绘制实体光源与天空光。 */
    public void updateLights(ClientLevel world) {
        if (world == null) return;
        updateSkyLight(world);
        drawActiveLights();
    }

    // 实体光源管理。

    /** 更新手持物、掉落物等发光实体对应的光源。 */
    public void updateEntityLights(ClientLevel world, Camera camera, float tickDelta) {
        if (world == null || camera == null) return;

        entityLights.beginFrame();
        placedBeaconLights.beginFrame();
        lightOwnerIds.clear();
        float frameDtSeconds = entityLightFrameDtSeconds();
        boolean localFirstPersonRigUpdated = false;

        for (Entity entity : world.entitiesForRendering()) {
            if (entity instanceof ItemEntity itemEntity) {
                EntityLightSpec spec = itemLightSpec(itemEntity.getItem());
                if (spec != null) {
                    ensureEntityLight(
                            entity, spec, null, EntityLightKey.item(entity.getId()));
                }
            } else if (entity instanceof LivingEntity living) {
                if (isLocalFirstPersonPlayer(living)) {
                    updateLocalFirstPersonLights(
                            world, camera, living, tickDelta, frameDtSeconds);
                    localFirstPersonRigUpdated = true;
                } else {
                    updateHandLight(living, EquipmentSlot.MAINHAND,
                            EntityLightKey.mainHand(entity.getId()), tickDelta);
                    updateHandLight(living, EquipmentSlot.OFFHAND,
                            EntityLightKey.offHand(entity.getId()), tickDelta);
                }
            } else if (entity instanceof Display.BlockDisplay display) {
                ensureDisplayBeaconLight(display, tickDelta);
            }
        }

        double beaconAnimationTick = CopperBeaconAnimationClock.sample(world, tickDelta);
        for (CopperBeaconBlockEntity beacon : CopperBeaconBlockEntity.loaded()) {
            if (!beacon.isRemoved() && beacon.getLevel() == world) {
                ensurePlacedBeaconLight(beacon, beaconAnimationTick);
            }
        }

        if (!localFirstPersonRigUpdated) {
            heldLightPlacement.clear();
            shadowModelPlacement.clear();
            firstPersonShadowModelOffset = Vec3.ZERO;
        }

        entityLights.endFrame();
        placedBeaconLights.endFrame();
    }

    /** 检查指定实体是否在当前更新周期内申请了光源。 */
    public boolean ownsLightThisFrame(int entityId) {
        return lightOwnerIds.contains(entityId);
    }

    private void ensurePlacedBeaconLight(
            CopperBeaconBlockEntity beacon, double animationTick) {
        if (!beacon.isActive() || beacon.getIntensityMultiplier() <= 0.0f) {
            return;
        }

        BlockState state = beacon.getBlockState();
        int luminance = state.getLightEmission();
        if (luminance <= 0) {
            return;
        }

        CopperBeaconPose.evaluate(
                state.getValue(CopperBeaconBlock.MOUNT),
                state.getValue(BlockStateProperties.FACING),
                beacon.yawAngleAt(animationTick),
                beacon.pitchAngleAt(animationTick),
                scratchPlacedBeaconPose);
        Vector3f direction = scratchPlacedBeaconPose.direction();
        Vector3f emitter = scratchPlacedBeaconPose.emitter();
        Vector3f xAxis = scratchPlacedBeaconPose.xAxis();
        Vector3f yAxis = scratchPlacedBeaconPose.yAxis();
        BlockPos pos = beacon.getBlockPos();

        float red = CopperBeaconBlock.BEAM_COLOR.r();
        float green = CopperBeaconBlock.BEAM_COLOR.g();
        float blue = CopperBeaconBlock.BEAM_COLOR.b();
        if (beacon.getDye().getItem() instanceof DyeItem) {
            int color = beacon.getLensTint();
            red = ((color >>> 16) & 0xFF) / 255.0f;
            green = ((color >>> 8) & 0xFF) / 255.0f;
            blue = (color & 0xFF) / 255.0f;
        }

        float intensity = BeaconBeam.intensity(luminance)
                * beacon.getIntensityMultiplier();
        LightInfoLightShaping shaping = new LightInfoLightShaping();
        shaping.direction = new Float3D(direction.x(), direction.y(), direction.z());
        shaping.coneAngleDegrees = beacon.getConeAngle();
        shaping.coneSoftness = BeaconBeam.CONE_SOFTNESS;
        shaping.focusExponent = BeaconBeam.FOCUS_EXPONENT;

        try {
            LightInfo info = LightInfo.builder()
                    .radiance(red * intensity, green * intensity, blue * intensity)
                    .diskExt(LightInfoDiskEXT.builder()
                            .position(
                                    renderOrigin.relativeX(pos.getX()) + emitter.x(),
                                    renderOrigin.relativeY(pos.getY()) + emitter.y(),
                                    renderOrigin.relativeZ(pos.getZ()) + emitter.z())
                            .xAxis(xAxis.x(), xAxis.y(), xAxis.z())
                            .xRadius(BeaconBeam.RADIUS)
                            .yAxis(yAxis.x(), yAxis.y(), yAxis.z())
                            .yRadius(BeaconBeam.RADIUS)
                            .direction(direction.x(), direction.y(), direction.z())
                            .shaping(shaping)
                            .volumetricRadianceScale(BeaconBeam.VOLUMETRIC_SCALE)
                            .build())
                    .build();
            placedBeaconLights.touch(beacon, info);
        } catch (RemixException e) {
            LOGGER.error(
                    "Failed to update Copper Beacon light at {}: {}",
                    beacon.getBlockPos(),
                    e.getMessage());
        }
    }

    /** 处理一只手的光源。聚光灯采用有方向的光束，普通物品按方块规则定位。 */
    private void updateHandLight(LivingEntity holder, EquipmentSlot slot,
                                 EntityLightKey key, float tickDelta) {
        ItemStack stack = holder.getItemBySlot(slot);
        // 不标记光源键，帧末扫描就会移除熄灭的光源。
        if (!HeldLightState.isLit(holder, stack)) return;
        if (ensureHeldBeaconLight(holder, stack, slot, key, tickDelta)) return;

        EntityLightSpec spec = itemLightSpec(stack);
        if (spec != null) {
            ensureEntityLight(holder, spec, slot, key);
        }
    }

    private void updateLocalFirstPersonLights(
            ClientLevel world, Camera camera, LivingEntity player,
            float tickDelta, float frameDtSeconds) {
        List<PendingAnalyticLight> pending = new ArrayList<>(2);
        collectLocalFirstPersonLight(
                world, camera, player, EquipmentSlot.MAINHAND,
                EntityLightKey.mainHand(player.getId()), tickDelta, frameDtSeconds, pending);
        collectLocalFirstPersonLight(
                world, camera, player, EquipmentSlot.OFFHAND,
                EntityLightKey.offHand(player.getId()), tickDelta, frameDtSeconds, pending);

        List<FirstPersonShadowModelPlacement.LightConstraint> constraints =
                new ArrayList<>(pending.size());
        for (PendingAnalyticLight light : pending) {
            constraints.add(new FirstPersonShadowModelPlacement.LightConstraint(
                    light.position, light.emitterRadius, light.shadowClearance));
        }

        firstPersonShadowModelOffset = shadowModelPlacement.resolve(
                world, camera, player, constraints, frameDtSeconds);
        Vec3 displacedHeadCenter = camera.getPosition().add(firstPersonShadowModelOffset);

        // 手持光源只照亮表面，不参与空气散射。避免跟随相机移动的光源在体积光历史中拖影。
        for (int index = 0; index < pending.size(); index++) {
            PendingAnalyticLight light = pending.get(index).withoutVolumetricContribution();
            submitEntityLight(
                    light,
                    FirstPersonShadowModelPlacement.clearanceRadianceScale(
                            displacedHeadCenter, constraints.get(index)));
        }
    }

    private void collectLocalFirstPersonLight(
            ClientLevel world, Camera camera, LivingEntity player,
            EquipmentSlot slot, EntityLightKey key,
            float tickDelta, float frameDtSeconds,
            List<PendingAnalyticLight> pending) {
        ItemStack stack = player.getItemBySlot(slot);
        if (!HeldLightState.isLit(player, stack)) {
            heldLightPlacement.reset(slot);
            return;
        }
        SpotLightBlock beacon = heldBeacon(stack);
        if (beacon != null) {
            heldLightPlacement.reset(slot);
            PendingAnalyticLight light = createPendingHeldBeaconLight(
                    world, camera, player, beacon, slot, key, tickDelta);
            if (light != null) {
                pending.add(light);
            }
            return;
        }

        EntityLightSpec spec = itemLightSpec(stack);
        if (spec == null) {
            heldLightPlacement.reset(slot);
            return;
        }

        float emitterRadius = spec.radius * RemixFirstPersonPass.VIEW_MODEL_SCALE;
        Vec3 position = heldLightPlacement.resolve(
                world,
                camera,
                player,
                slot,
                emitterRadius,
                frameDtSeconds);
        pending.add(createPendingSphereLight(
                key,
                spec,
                position,
                emitterRadius,
                powerPreservingRadianceScale(RemixFirstPersonPass.VIEW_MODEL_SCALE)));
    }

    private void ensureEntityLight(Entity entity, EntityLightSpec spec,
                                   EquipmentSlot lightSlot, EntityLightKey key) {
        ensureSphereEntityLight(key, spec, lightPosition(entity, lightSlot), spec.radius, 1.0f);
    }

    private void ensureSphereEntityLight(
            EntityLightKey key, EntityLightSpec spec, Vec3 position,
            float emitterRadius, float radianceScale) {
        submitEntityLight(
                createPendingSphereLight(key, spec, position, emitterRadius, radianceScale),
                1.0f);
    }

    private static PendingAnalyticLight createPendingSphereLight(
            EntityLightKey key, EntityLightSpec spec, Vec3 position,
            float emitterRadius, float radianceScale) {
        return new PendingAnalyticLight(
                key,
                position,
                emitterRadius,
                FirstPersonShadowModelPlacement.TARGET_LIGHT_GAP,
                spec.color[0] * spec.intensity * radianceScale,
                spec.color[1] * spec.intensity * radianceScale,
                spec.color[2] * spec.intensity * radianceScale,
                spec.volumetricRadianceScale,
                null);
    }

    private void submitEntityLight(
            PendingAnalyticLight light, float radianceScale) {
        lightOwnerIds.add(light.key.entityId());
        float x = renderOrigin.relativeX(light.position.x);
        float y = renderOrigin.relativeY(light.position.y);
        float z = renderOrigin.relativeZ(light.position.z);
        try {
            LightInfo.Builder lightBuilder = LightInfo.builder()
                    .radiance(
                            light.radianceR * radianceScale,
                            light.radianceG * radianceScale,
                            light.radianceB * radianceScale);
            if (light.diskBasis != null) {
                DiskBasis basis = light.diskBasis;
                var diskBuilder = LightInfoDiskEXT.builder()
                        .position(x, y, z)
                        .xAxis(
                                (float) basis.xAxis.x,
                                (float) basis.xAxis.y,
                                (float) basis.xAxis.z)
                        .xRadius(light.emitterRadius)
                        .yAxis(
                                (float) basis.yAxis.x,
                                (float) basis.yAxis.y,
                                (float) basis.yAxis.z)
                        .yRadius(light.emitterRadius)
                        .direction(
                                (float) basis.direction.x,
                                (float) basis.direction.y,
                                (float) basis.direction.z)
                        .volumetricRadianceScale(light.volumetricRadianceScale);
                if (light.shaping != null) {
                    diskBuilder.shaping(light.shaping);
                }
                putLight(light.key, lightBuilder.diskExt(diskBuilder.build()).build());
                return;
            }

            var sphereBuilder = LightInfoSphereEXT.builder()
                    .position(x, y, z)
                    .radius(light.emitterRadius)
                    .volumetricRadianceScale(light.volumetricRadianceScale);
            if (light.shaping != null) {
                sphereBuilder.shaping(light.shaping);
            }

            LightInfo info = lightBuilder.sphereExt(sphereBuilder.build()).build();

            putLight(light.key, info);
        } catch (RemixException e) {
            LOGGER.error("Failed to create entity light for {}: {}", light.key, e.getMessage());
        }
    }

    static float powerPreservingRadianceScale(float radiusScale) {
        return 1.0f / (radiusScale * radiusScale);
    }

    /** 按键创建光源，已存在时原地更新。 */
    private void putLight(EntityLightKey key, LightInfo info) throws RemixException {
        entityLights.touch(key, info);
    }

    // 展示实体与手持物光束。

    /** 为携带信标的方块展示实体逐帧生成光束。 */
    private void ensureDisplayBeaconLight(Display.BlockDisplay display, float tickDelta) {
        Display.BlockDisplay.BlockRenderState data = display.blockRenderState();
        if (data == null) return;

        BlockState state = data.blockState();
        if (!(state.getBlock() instanceof SpotLightBlock beacon)) return;

        int luminance = state.getLightEmission();
        if (luminance <= 0) return;

        // 显示数据在实体生成后一个游戏刻才到达，就绪前暂不提交。
        Display.RenderState renderState = display.renderState();
        if (renderState == null) return;

        EntityLightKey key = EntityLightKey.blockDisplay(display.getId());

        Transformation transform =
                renderState.transformation().get(display.calculateInterpolationProgress(tickDelta));
        Matrix4f matrix = transform.getMatrix();

        // 与原版展示实体渲染器的公告板旋转算法保持一致。
        float yaw = Mth.rotLerp(tickDelta, display.yRotO, display.getYRot());
        float pitch = Mth.lerp(tickDelta, display.xRotO, display.getXRot());
        Quaternionf billboard = scratchBillboard.rotationYXZ(
                -Mth.DEG_TO_RAD * yaw,
                Mth.DEG_TO_RAD * pitch,
                0.0f);

        Direction facing = state.getValue(BlockStateProperties.FACING);
        Direction mount = state.getValue(CopperBeaconBlock.MOUNT);
        CopperBeaconPose.evaluate(
                mount, facing, 0.0f, 0.0f, scratchDisplayBeaconPose);

        Vector3f beam = scratchBeam.set(facing.getStepX(), facing.getStepY(), facing.getStepZ());
        matrix.transformDirection(beam);
        billboard.transform(beam);
        if (beam.lengthSquared() < MIN_BEAM_LENGTH_SQ) return;
        beam.normalize();

        // 展示实体在单位立方体内绘制模型，以最小角为原点，需要将灯头位置转换到世界坐标。
        Vector3f lens = scratchLens.set(
                BeaconBeam.lensLocal(mount.getStepX(), facing.getStepX()),
                BeaconBeam.lensLocal(mount.getStepY(), facing.getStepY()),
                BeaconBeam.lensLocal(mount.getStepZ(), facing.getStepZ()));
        matrix.transformPosition(lens);
        billboard.transform(lens);
        Vec3 displayPos = display.getPosition(tickDelta);

        Vector3f diskX = scratchDiskX.set(scratchDisplayBeaconPose.xAxis());
        matrix.transformDirection(diskX);
        billboard.transform(diskX);
        float xRadius = BeaconBeam.RADIUS * diskX.length();
        if (xRadius < MIN_DISPLAY_BEACON_RADIUS) return;
        diskX.normalize();

        Vector3f diskY = scratchDiskY.set(scratchDisplayBeaconPose.yAxis());
        matrix.transformDirection(diskY);
        billboard.transform(diskY);
        diskY.fma(-diskY.dot(diskX), diskX);
        float yRadius = BeaconBeam.RADIUS * diskY.length();
        if (yRadius < MIN_DISPLAY_BEACON_RADIUS) return;
        diskY.normalize();

        LightEntry.ColorOverride color = beacon.beamColor();
        // 展示实体灯塔的扫射亮度单独调整，不影响放置或手持的信标。
        float intensity = BeaconBeam.displayIntensity(luminance);
        float r = color.hasColor() ? color.r() : 1.0f;
        float g = color.hasColor() ? color.g() : 1.0f;
        float b = color.hasColor() ? color.b() : 1.0f;

        LightInfoLightShaping shaping = new LightInfoLightShaping();
        shaping.direction = new Float3D(beam.x(), beam.y(), beam.z());
        shaping.coneAngleDegrees = BeaconBeam.CONE_ANGLE_DEGREES;
        shaping.coneSoftness = BeaconBeam.CONE_SOFTNESS;
        shaping.focusExponent = BeaconBeam.FOCUS_EXPONENT;

        // 只有确定光束有效才登记光源，提前退出时旧光束应被回收。
        lightOwnerIds.add(key.entityId());

        try {
            LightInfo info = LightInfo.builder()
                    .radiance(r * intensity, g * intensity, b * intensity)
                    .diskExt(LightInfoDiskEXT.builder()
                            .position(
                                    renderOrigin.relativeX(displayPos.x + lens.x()),
                                    renderOrigin.relativeY(displayPos.y + lens.y()),
                                    renderOrigin.relativeZ(displayPos.z + lens.z()))
                            .xAxis(diskX.x(), diskX.y(), diskX.z())
                            .xRadius(xRadius)
                            .yAxis(diskY.x(), diskY.y(), diskY.z())
                            .yRadius(yRadius)
                            .direction(beam.x(), beam.y(), beam.z())
                            .shaping(shaping)
                            .volumetricRadianceScale(BeaconBeam.DISPLAY_VOLUMETRIC_SCALE)
                            .build())
                    .build();

            putLight(key, info);
        } catch (RemixException e) {
            LOGGER.error("Failed to create display beacon light for {}: {}", key, e.getMessage());
        }
    }

    /** 为实体手中的聚光灯方块逐帧生成光束。 */
    private boolean ensureHeldBeaconLight(LivingEntity holder, ItemStack stack, EquipmentSlot slot,
                                          EntityLightKey key, float tickDelta) {
        SpotLightBlock beacon = heldBeacon(stack);
        if (beacon == null) {
            return false;
        }

        // 熄灭时不标记光源键，交由本帧末尾的回收过程移除。

        PendingAnalyticLight light = createPendingHeldBeaconLight(
                null, null, holder, beacon, slot, key, tickDelta);
        if (light != null) {
            submitEntityLight(light, 1.0f);
        }
        return true;
    }

    private static SpotLightBlock heldBeacon(ItemStack stack) {
        if (stack == null || stack.isEmpty()
                || !(stack.getItem() instanceof BlockItem blockItem)
                || !(blockItem.getBlock() instanceof SpotLightBlock beacon)) {
            return null;
        }
        return beacon;
    }

    private PendingAnalyticLight createPendingHeldBeaconLight(
            ClientLevel collisionWorld, Camera collisionCamera, LivingEntity holder,
            SpotLightBlock beacon, EquipmentSlot slot,
            EntityLightKey key, float tickDelta) {
        int luminance = beacon.defaultBlockState().getLightEmission();
        if (luminance <= 0) return null;

        // 方向按构造应为单位向量，但仍须修正三角函数近似引入的长度误差。
        Vec3 look = holder.getViewVector(tickDelta).normalize();

        boolean localFirstPerson = isLocalFirstPersonPlayer(holder);
        Vec3 capturedPosition = localFirstPerson
                ? heldLightPositions.position(slot)
                : null;
        float viewModelScale = capturedPosition != null
                ? RemixFirstPersonPass.VIEW_MODEL_SCALE
                : 1.0f;
        Vec3 handPosition = capturedPosition != null
                ? capturedPosition
                : lightPosition(holder, slot);
        Vec3 lensOffsetDirection = localFirstPerson
                ? HeldLightPlacement.horizontalForward(holder.getYRot())
                : look;
        float emitterRadius = BeaconBeam.RADIUS * viewModelScale;
        Vec3 pos = handPosition.add(
                lensOffsetDirection.scale(BeaconBeam.HELD_LENS_OFFSET));
        float coneAngle = BeaconBeam.CONE_ANGLE_DEGREES;
        if (localFirstPerson && collisionWorld != null && collisionCamera != null) {
            Vec3 collisionOrigin = collisionCamera.getPosition();
            Vec3 preferredOffset = pos.subtract(collisionOrigin);
            double preferredDistance = preferredOffset.length();
            if (preferredDistance > 1.0e-6) {
                Vec3 collisionDirection = preferredOffset.scale(1.0 / preferredDistance);
                double collisionLimitedDistance = HeldLightPlacement.collisionLimitedDistance(
                        collisionWorld,
                        holder,
                        collisionOrigin,
                        collisionDirection,
                        preferredDistance,
                        emitterRadius + HeldLightPlacement.WALL_CLEARANCE);
                pos = collisionOrigin.add(
                        collisionDirection.scale(collisionLimitedDistance));
                coneAngle = BeaconBeam.heldConeAngle(
                        collisionLimitedDistance / preferredDistance);
            }
        }

        LightEntry.ColorOverride color = beacon.beamColor();
        float intensity = BeaconBeam.heldIntensity(luminance)
                * BeaconBeam.heldConeRadianceScale(coneAngle)
                * powerPreservingRadianceScale(viewModelScale);
        float r = color.hasColor() ? color.r() : 1.0f;
        float g = color.hasColor() ? color.g() : 1.0f;
        float b = color.hasColor() ? color.b() : 1.0f;

        LightInfoLightShaping shaping = new LightInfoLightShaping();
        shaping.direction = new Float3D((float) look.x, (float) look.y, (float) look.z);
        shaping.coneAngleDegrees = coneAngle;
        shaping.coneSoftness = BeaconBeam.CONE_SOFTNESS;
        shaping.focusExponent = BeaconBeam.FOCUS_EXPONENT;

        float yawRadians = holder.getYRot() * Mth.DEG_TO_RAD;
        Vec3 diskX = new Vec3(
                Mth.cos(yawRadians),
                0.0,
                Mth.sin(yawRadians));
        Vec3 diskY = look.cross(diskX).normalize();
        return new PendingAnalyticLight(
                key,
                pos,
                emitterRadius,
                BeaconBeam.HELD_SHADOW_CLEARANCE,
                r * intensity,
                g * intensity,
                b * intensity,
                BeaconBeam.HELD_VOLUMETRIC_SCALE,
                shaping,
                new DiskBasis(diskX, diskY, look));
    }

    private Vec3 lightPosition(Entity entity, EquipmentSlot lightSlot) {
        if (lightSlot != null && entity instanceof LivingEntity living) {
            float yawRad = living.getVisualRotationYInDegrees() * Mth.DEG_TO_RAD;
            double forwardX = -Mth.sin(yawRad);
            double forwardZ = Mth.cos(yawRad);
            double rightX = forwardZ;
            double rightZ = -forwardX;
            double sideSign = handSideSign(living, lightSlot);
            return entity.position().add(
                    forwardX * HELD_LIGHT_FORWARD_OFFSET + rightX * sideSign * HELD_LIGHT_SIDE_OFFSET,
                    HELD_LIGHT_HEIGHT_OFFSET,
                    forwardZ * HELD_LIGHT_FORWARD_OFFSET + rightZ * sideSign * HELD_LIGHT_SIDE_OFFSET);
        }

        return entity.position().add(0, entity.getBbHeight() * 0.75, 0);
    }

    private static boolean isLocalFirstPersonPlayer(LivingEntity holder) {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && holder == client.player
                && client.options.getCameraType().isFirstPerson();
    }

    private float entityLightFrameDtSeconds() {
        long now = System.nanoTime();
        long previous = lastEntityLightUpdateNanos;
        lastEntityLightUpdateNanos = now;
        return previous == 0L ? 0.0f : (now - previous) / 1.0e9f;
    }

    private static double handSideSign(LivingEntity living, EquipmentSlot slot) {
        boolean mainHandIsRight = living.getMainArm() == HumanoidArm.RIGHT;
        boolean selectedHandIsMain = slot == EquipmentSlot.MAINHAND;
        return mainHandIsRight == selectedHandIsMain ? -1.0 : 1.0;
    }

    private EntityLightSpec itemLightSpec(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem bi)) {
            return null;
        }

        Block block = bi.getBlock();
        // 跳过下方的规则光源和发光度回退路径，防止重复照明。
        if (block instanceof OverridesItemLight) {
            return null;
        }

        BlockState state = block.defaultBlockState();
        int luminance = state.getLightEmission();
        if (luminance <= 0) {
            return null;
        }

        float[] fallbackColor = itemLightColor(block);
        EntityLightSpec best = null;
        for (LightEntry entry : BlockLightRuleManager.resolve(state, ITEM_LIGHT_RULE_POS,
                BlockLightRuleManager.fixedCentroid(ITEM_LIGHT_RULE_CENTROID))) {
            float intensity = effectiveIntensity(entry);
            float[] color = entry.hasColor()
                    ? new float[]{entry.colorR(), entry.colorG(), entry.colorB()}
                    : fallbackColor;
            // 先计算辐亮度，再对半径应用下限，以免小光源的能量发生突变。
            best = EntityLightSpec.brighter(best, new EntityLightSpec(
                    intensity,
                    Math.max(ENTITY_LIGHT_RADIUS, entry.radius()),
                    color,
                    entry.volumetricRadianceScale()));
        }

        if (best != null) {
            return best;
        }

        return new EntityLightSpec(
                luminance * RULELESS_ITEM_RADIANCE_PER_LIGHT_LEVEL,
                ENTITY_LIGHT_RADIUS,
                fallbackColor,
                0.3f);
    }

    private static float effectiveIntensity(LightEntry entry) {
        float baseIntensity = entry.hasIntensity()
                ? entry.intensity()
                : entry.lightLevel() * LightPowerPolicy.RADIANCE_PER_LIGHT_LEVEL;
        baseIntensity *= entry.authoredIntensityMultiplier();
        return BlockLightIntensityControls.apply(
                ResourceIds.parse(entry.key().ruleId()), baseIntensity);
    }

    private float[] itemLightColor(Block block) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
        return textures.getLightColorForBlock(id.getNamespace(), id.getPath());
    }

    /** 待提交的实体光源。位置保存为绝对世界坐标，提交时再减去渲染原点。 */
    record PendingAnalyticLight(
            EntityLightKey key,
            Vec3 position,
            float emitterRadius,
            double shadowClearance,
            float radianceR,
            float radianceG,
            float radianceB,
            float volumetricRadianceScale,
            LightInfoLightShaping shaping,
            DiskBasis diskBasis) {

        PendingAnalyticLight(
                EntityLightKey key,
                Vec3 position,
                float emitterRadius,
                double shadowClearance,
                float radianceR,
                float radianceG,
                float radianceB,
                float volumetricRadianceScale,
                LightInfoLightShaping shaping) {
            this(
                    key,
                    position,
                    emitterRadius,
                    shadowClearance,
                    radianceR,
                    radianceG,
                    radianceB,
                    volumetricRadianceScale,
                    shaping,
                    null);
        }

        /** 保留表面照明，移除该光源对雾和降雨散射的贡献。 */
        PendingAnalyticLight withoutVolumetricContribution() {
            return new PendingAnalyticLight(
                    key, position, emitterRadius, shadowClearance,
                    radianceR, radianceG, radianceB, 0.0f, shaping, diskBasis);
        }
    }

    record DiskBasis(Vec3 xAxis, Vec3 yAxis, Vec3 direction) {}

    private record EntityLightSpec(float intensity, float radius, float[] color, float volumetricRadianceScale) {
        private static EntityLightSpec brighter(EntityLightSpec a, EntityLightSpec b) {
            if (a == null) return b;
            if (b == null) return a;
            return b.intensity > a.intensity ? b : a;
        }
    }

    private record EntityLightKey(int entityId, Kind kind) {
        private static EntityLightKey item(int entityId) {
            return new EntityLightKey(entityId, Kind.ITEM);
        }

        private static EntityLightKey mainHand(int entityId) {
            return new EntityLightKey(entityId, Kind.MAIN_HAND);
        }

        private static EntityLightKey offHand(int entityId) {
            return new EntityLightKey(entityId, Kind.OFF_HAND);
        }

        private static EntityLightKey blockDisplay(int entityId) {
            return new EntityLightKey(entityId, Kind.BLOCK_DISPLAY);
        }

    }

    private enum Kind {
        ITEM,
        MAIN_HAND,
        OFF_HAND,
        BLOCK_DISPLAY
    }

    // 天空光源。

    private void updateSkyLight(ClientLevel world) {
        // 只有普通天空具有日月，末地和下界不提交日月平行光。
        skyLights.update(
                world.effects().skyType() == DimensionSpecialEffects.SkyType.NORMAL,
                world.getTimeOfDay(0f),
                world.getRainLevel(0.0f),
                world.getThunderLevel(0.0f));
    }

    // 光源生命周期管理。

    private void drawActiveLights() {
        try {
            skyLights.draw();
            entityLights.draw(remixApi);
            placedBeaconLights.draw(remixApi);
        } catch (RemixException e) {
            LOGGER.error("Failed to draw lights: {}", e.getMessage());
        }
    }

    public int getLightCount() {
        return entityLights.size()
                + placedBeaconLights.size()
                + skyLights.lightCount();
    }

    public void clear() {
        entityLights.clear();
        placedBeaconLights.clear();
        lightOwnerIds.clear();
        heldLightPlacement.clear();
        shadowModelPlacement.clear();
        firstPersonShadowModelOffset = Vec3.ZERO;
        lastEntityLightUpdateNanos = 0L;

        LOGGER.info("Light manager cleared");
    }

}
