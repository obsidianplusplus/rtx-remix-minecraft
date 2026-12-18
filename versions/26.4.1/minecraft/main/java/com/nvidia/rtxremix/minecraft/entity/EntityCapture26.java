/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.RenderOrigin;
import com.nvidia.rtxremix.minecraft.mixin.EntityRenderSetupAccessor;
import com.nvidia.rtxremix.minecraft.mixin.EntityRenderTypeAccessor;
import com.nvidia.rtxremix.minecraft.mixin.EntityTextureBindingAccessor;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在原版提取状态、生成提交节点、按材质批量绘制三个阶段之间传递实体身份。
 * 模型和手持物使用原版已经计算的姿态，只在渲染线程将结果交给共享提交器。
 */
public final class EntityCapture26 implements AutoCloseable, EntitySubmissionAdapter {
    private static EntityCapture26 active;
    private final RemixEntitySubmitter submitter;
    private final Map<Identifier, EntityTextureKey> textures = new HashMap<>();
    private final IdentityHashMap<Object, Capture> owners = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Capture> nodes = new IdentityHashMap<>();
    private final ArrayList<Capture> pool = new ArrayList<>();
    private final ArrayList<Capture> scopes = new ArrayList<>();
    private final Object handOwner = new Object();
    private final Matrix4f correction = new Matrix4f();
    private final Matrix4f adjusted = new Matrix4f();
    private int used;
    private Capture hands;
    private PlayerRenderState player;
    private Capture model;
    private CapturedLayer26 layer;
    private UvMapping mapping;
    private CameraRenderState camera;

    public EntityCapture26(RemixAPI api, RenderOrigin origin, BlockTextureManager textures) {
        submitter = new RemixEntitySubmitter(api, null, new EntityTextures26(textures), this, origin);
    }

    public void begin() {
        reset();
        camera = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        active = this;
    }

    private Capture capture(Object owner, EntityRenderState state) {
        Capture found = owners.get(owner);
        if (found != null) return found;
        if (used == pool.size()) pool.add(new Capture());
        Capture next = pool.get(used++);
        next.owner = owner;
        next.state = state;
        next.camera = camera;
        owners.put(owner, next);
        return next;
    }

    public static void enterOwner(Object state) {
        var self = active;
        if (self == null) return;
        Object owner = ((EntityOwner26) state).rtxremix$owner();
        self.scopes.add(owner == null ? null
                : self.capture(owner, state instanceof EntityRenderState entity ? entity : null));
    }

    public static void leaveOwner() {
        if (active != null && !active.scopes.isEmpty()) active.scopes.removeLast();
    }

    public static void remember(Object node) {
        var self = active;
        if (self == null || self.scopes.isEmpty()) return;
        Capture owner = self.scopes.getLast();
        if (owner != null) self.nodes.put(node, owner);
    }

    private Capture ownerOf(Object node) {
        return hands == null ? nodes.get(node) : hands;
    }

    public static void beginHands(CameraRenderState camera, PlayerRenderState player) {
        var self = active;
        if (self == null || !player.hasPlayer || !camera.isFirstPerson) return;
        self.player = player;
        self.hands = self.capture(self.handOwner, null);
        viewCorrection(self.correction, camera.projectionMatrix.m11(), camera.hudFov, camera.viewRotationMatrix);
    }

    /** 原版手臂矩阵已乘逆视图旋转。还原相机空间后，按世界和手持视场角之比校正横纵尺度。 */
    static void viewCorrection(Matrix4f destination, float projectionY, float hudFov, Matrix4fc rotation) {
        double denominator = Math.abs(projectionY) * Math.tan(Math.toRadians(hudFov) * 0.5);
        float fov = Double.isFinite(denominator) && denominator > 1e-6 ? (float) (1 / denominator) : 1f;
        float scale = EntityRenderContext.VIEW_MODEL_SCALE;
        destination.identity().scale(fov * scale, fov * scale, scale).mul(rotation);
    }

    public static void endHands() {
        if (active == null) return;
        active.player = null;
        active.hands = null;
    }

    private EntityTextureKey key(Identifier id) {
        return textures.computeIfAbsent(id, value ->
                new EntityTextureKey(value.getNamespace(), value.getPath(), value));
    }

    public static void beginModel(ModelFeatureRenderer.Submit<?> node) {
        var self = active;
        if (self == null) return;
        self.layer = null;
        self.model = self.ownerOf(node);
        if (self.model == null || node.sheetedDecalPose() != null) return;
        RenderType type = node.renderType();
        if (type.isOutline()) return;
        var access = (EntityRenderTypeAccessor) type;
        var setup = access.rtxremix$setup();
        var bindings = ((EntityRenderSetupAccessor) (Object) setup).rtxremix$textures();
        if (!(bindings.get("Sampler0") instanceof EntityTextureBindingAccessor source)) return;
        Identifier id = source.rtxremix$location();
        if (id == null || id.getPath().equals("textures/atlas/particles.png")) return;
        self.mapping = node.uvMapping();
        EntitySurfaceMode mode = surface(access.rtxremix$name(), type.hasBlending(), self.hands != null);
        self.layer = self.model.layer(self.key(id), mode);
    }

    static EntitySurfaceMode surface(String name, boolean blending, boolean hand) {
        if ("eyes".equals(name) || "entity_translucent_emissive".equals(name)) {
            return EntitySurfaceMode.EMISSIVE;
        }
        if (hand || !blending) return EntitySurfaceMode.CUTOUT;
        return EntitySurfaceMode.TRANSLUCENT;
    }

    public static void cube(ModelPart.Cube cube, PoseStack.Pose pose, int color, int overlay) {
        var self = active;
        if (self == null || self.layer == null || cube.polygons.length == 0) return;
        self.layer.cube(cube.polygons, self.mapping, self.bone(self.model, pose), overlay(color, overlay));
    }

    public static void endModel() {
        if (active == null) return;
        active.model = null;
        active.mapping = null;
        active.layer = null;
    }

    private int bone(Capture capture, PoseStack.Pose pose) {
        Matrix4fc matrix = pose.pose();
        if (capture == hands) matrix = correction.mul(matrix, adjusted);
        return capture.bone(matrix);
    }

    public static void item(ItemFeatureRenderer.Submit node) {
        var self = active;
        if (self == null || node.displayContext() == ItemDisplayContext.GUI) return;
        Capture capture = self.ownerOf(node);
        if (capture == null || node.quads().isEmpty()) return;
        int bone = self.bone(capture, node.pose());
        ItemStack stack = self.itemStack(capture, node.displayContext());
        for (int i = 0; i < node.quads().size(); i++) {
            var quad = node.quads().get(i);
            var material = quad.materialInfo();
            var id = material.sprite().atlasLocation();
            if (id.getPath().equals("textures/atlas/particles.png")) continue;
            boolean transparent = material.layer() == ChunkSectionLayer.TRANSLUCENT;
            int blockLayer = "minecraft".equals(id.getNamespace()) && "textures/atlas/blocks.png".equals(id.getPath())
                    ? blockLayer(stack, transparent) : EntityRenderContext.NO_BLOCK_ITEM;
            int tint = material.tintIndex();
            int color = tint >= 0 && tint < node.tintLayers().length ? node.tintLayers()[tint] : -1;
            var layer = capture.layer(self.key(id),
                    transparent ? EntitySurfaceMode.TRANSLUCENT : EntitySurfaceMode.CUTOUT);
            layer.quad(quad, bone, overlay(color, node.overlayCoords()), blockLayer);
        }
    }

    private ItemStack itemStack(Capture owner, ItemDisplayContext context) {
        if (owner == hands) {
            var arms = player.firstPersonHandsAndItems;
            HumanoidArm mainArm = player.avatarRenderState == null ? HumanoidArm.RIGHT : player.avatarRenderState.mainArm;
            boolean left = context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
            return left == (mainArm == HumanoidArm.LEFT) ? arms.mainHandItem : arms.offHandItem;
        }
        if (owner.state instanceof ArmedEntityRenderState armed) {
            if (context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND) return armed.leftHandItemStack;
            if (context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return armed.rightHandItemStack;
        }
        return ItemStack.EMPTY;
    }

    static int blockLayer(ItemStack stack, boolean transparent) {
        if (stack != null && stack.getItem() instanceof BlockItem item) {
            var block = item.getBlock();
            if (block == Blocks.ICE) return BlockTextureManager.L_ICE;
            if (block == Blocks.GLASS || block == Blocks.GLASS_PANE) return BlockTextureManager.L_GLASS;
            if (block instanceof StainedGlassBlock || block instanceof StainedGlassPaneBlock) {
                return EntityRenderContext.STAINED_GLASS_ITEM;
            }
        }
        return transparent ? BlockTextureManager.L_TRANS : BlockTextureManager.L_CUTOUT;
    }

    /** 按原版叠加纹理的两段颜色曲线混合受伤红光和白色闪光，保持原透明度。 */
    static int overlay(int argb, int packed) {
        boolean hurt = (packed >>> 16) < 8;
        int alpha = hurt ? 178 : (int) ((1f - Math.min(15, packed & 65535) * 0.05f) * 255f);
        if (alpha == 255) return argb;
        int gb = hurt ? 0 : 255;
        return (argb & 0xff000000) | (mix(255, argb >> 16 & 255, alpha) << 16)
                | (mix(gb, argb >> 8 & 255, alpha) << 8) | mix(gb, argb & 255, alpha);
    }

    private static int mix(int overlay, int base, int alpha) {
        return (overlay * (255 - alpha) + base * alpha + 127) / 255;
    }

    /** 返回最近一次提交的实体和手持物部件数，供游戏内状态面板核对。 */
    public int lastDrawCount() {
        return submitter.getLastDrawCount();
    }

    public void submit() {
        active = null;
        submitter.beginFrame();
        try {
            for (int i = 0; i < used; i++) {
                Capture current = pool.get(i);
                if (current.layers.isEmpty()) continue;
                if (current.owner == handOwner) {
                    var root = MinecraftRuntime.cameraToWorld();
                    if (root != null) submitter.submitEntity(current, root, InstanceCategoryBit.VIEW_MODEL,
                            RemixEntitySubmitter.NO_EXTRA_CATEGORIES);
                } else {
                    submitter.submitEntity(current, 0, 0, 0);
                }
            }
        } finally {
            reset();
            submitter.endFrame();
        }
    }

    private void reset() {
        if (active == this) active = null;
        for (int i = 0; i < used; i++) pool.get(i).reset();
        used = 0;
        owners.clear();
        nodes.clear();
        scopes.clear();
        hands = model = null;
        camera = null;
        player = null;
        mapping = null;
        layer = null;
    }

    public void clear() {
        reset();
        textures.clear();
        submitter.clear();
    }

    @Override
    public void close() {
        reset();
        textures.clear();
        pool.clear();
        submitter.close();
    }

    @Override public CapturedEntityGeometry createGeometryScratch() { return new CapturedLayer26(); }
    @Override public int beaconLensKind(Object owner, Object sprite) { return BEACON_LENS_NONE; }
    @Override public float beaconIntensityMultiplier(Object owner) { return 1f; }

    /** 原版模型支点已相对相机平移，因此根节点只需在双精度下减去渲染原点。 */
    static final class Capture implements CapturedEntity {
        Object owner;
        EntityRenderState state;
        CameraRenderState camera;
        final ArrayList<CapturedLayer26> layers = new ArrayList<>();
        final ArrayList<CapturedLayer26> free = new ArrayList<>();
        float[] bones = new float[12 * 8];
        int count;

        CapturedLayer26 layer(EntityTextureKey texture, EntitySurfaceMode mode) {
            for (int i = 0; i < layers.size(); i++) {
                var current = layers.get(i);
                if (current.texture == texture && current.mode == mode) return current;
            }
            CapturedLayer26 next = free.isEmpty() ? new CapturedLayer26() : free.removeLast();
            next.index = layers.size();
            next.mode = mode;
            next.texture = texture;
            layers.add(next);
            return next;
        }

        int bone(Matrix4fc m) {
            int i = count * 12;
            if (i == bones.length) bones = Arrays.copyOf(bones, i * 2);
            bones[i] = m.m00();     bones[i + 1] = m.m10(); bones[i + 2] = m.m20();  bones[i + 3] = m.m30();
            bones[i + 4] = m.m01(); bones[i + 5] = m.m11(); bones[i + 6] = m.m21();  bones[i + 7] = m.m31();
            bones[i + 8] = m.m02(); bones[i + 9] = m.m12(); bones[i + 10] = m.m22(); bones[i + 11] = m.m32();
            return count++;
        }

        void reset() {
            while (!layers.isEmpty()) {
                var current = layers.removeLast();
                current.clear();
                free.add(current);
            }
            owner = state = null;
            camera = null;
            count = 0;
        }

        @Override public Object owner() { return owner; }
        @Override public double worldX() { return camera.pos.x(); }
        @Override public double worldY() { return camera.pos.y(); }
        @Override public double worldZ() { return camera.pos.z(); }
        @Override public List<? extends CapturedEntityLayer> layers() { return layers; }
        @Override public float[] boneData() { return bones; }
        @Override public int boneCount() { return count; }
        @Override public boolean firstPersonLocalPlayer() { return false; }
    }
}
