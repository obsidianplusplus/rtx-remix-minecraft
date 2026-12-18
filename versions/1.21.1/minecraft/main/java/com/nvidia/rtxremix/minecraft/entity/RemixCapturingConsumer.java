/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.texture.SpriteCoordinates;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.joml.Matrix4f;

import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

/** 为 RTX Remix 捕获顶点的 {@link VertexConsumer}。矩阵输入保留局部几何，通过 {@link EntityRenderContext} 把姿态记作骨骼。长方体按对象记录，烘焙四边形保留变换前的坐标。复用数组，单层最多容纳 {@link #MAX_VERTICES} 个顶点。 */
public class RemixCapturingConsumer extends CaptureVertexInput implements CapturedEntityGeometry {

    /** 每个接收器的容量上限。普通实体通常不到 1500 个顶点，精细物品的侧壁需要额外空间。 */
    static final int MAX_VERTICES = CapturedEntityGeometry.MAX_VERTICES;

    private ResourceLocation textureId;
    private EntityTopology topology = EntityTopology.QUADS;
    /** 该层的顶点是否每帧重建，由请求渲染层时的状态决定。 */
    private boolean transientGeometry;
    /** 投影纹理坐标每隔多少格重复。为零时保留输入的纹理坐标。 */
    private int projectedTileBlocks;
    /** 垂直面的纵向重复周期，单位为方块。 */
    private int projectedSideHeightBlocks;
    private int projectedOriginX, projectedOriginY, projectedOriginZ;

    // 按顶点属性分别预分配数组，避免采集时创建临时对象。
    private int vertexCount = 0;
    private final float[] px = new float[MAX_VERTICES];
    private final float[] py = new float[MAX_VERTICES];
    private final float[] pz = new float[MAX_VERTICES];
    private final float[] nx = new float[MAX_VERTICES];
    private final float[] ny = new float[MAX_VERTICES];
    private final float[] nz = new float[MAX_VERTICES];
    private final float[] tu = new float[MAX_VERTICES];
    private final float[] tv = new float[MAX_VERTICES];
    /** 按 ARGB 打包为 0xAARRGGBB。Remix 从小端缓冲区按 VK_FORMAT_B8G8R8A8_UNORM 读取颜色，顺序错误会交换红蓝通道。 */
    private final int[] colors = new int[MAX_VERTICES];
    private final int[] boneIndices = new int[MAX_VERTICES];
    private final int[] texcoordBoundsMin = new int[MAX_VERTICES];
    private final int[] texcoordBoundsMax = new int[MAX_VERTICES];
    private final boolean[] generatedNormals = new boolean[MAX_VERTICES];

    // 当前顶点尚未提交的属性。
    private float vx, vy, vz;
    private float vnx, vny, vnz;
    private float vu, vv;
    private int vColor = 0xFFFFFFFF;
    private int vOverlay = OverlayTexture.NO_OVERLAY;
    private boolean vertexOpen = false;
    private boolean explicitNormal = false;
    private int currentVertexBoneIndex = -1;

    private final Matrix4f lastPose = new Matrix4f();
    private boolean lastPoseValid = false;

    // 刚性部件由共用同一枢轴的连续顶点组成。四边形必须完整，三角带按枢轴分段。闭合时立即计算哈希。容量能容纳每个四边形独立成段的情况，三角带超出上限的部分会被丢弃。
    private static final int MAX_PARTS = MAX_VERTICES / 4;
    private static final int VERTICES_PER_QUAD = 4;
    /** 长方体的几何保存在模型对象中，起始下标使用此标记。 */
    static final int NO_VERTICES = -1;
    /** 原版平面物品正反面分别位于 7.5/16 和 8.5/16。 */
    static final float CARD_FRONT_Z = 7.5f / 16f;
    static final float CARD_BACK_Z = 8.5f / 16f;
    // 图集重建后，旧精灵与轮廓一起回收。只有渲染线程读写此表。
    private static final Map<SpriteContents, ItemCard> CARDS = new WeakHashMap<>();
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;
    // 使用不同的哈希初值区分静态摘要、顶点槽和部件，避免退化输入发生碰撞。
    private static final long STATIC_QUAD_SCHEMA = 0x6a09e667f3bcc909L;
    private static final long STATIC_VERTEX_0 = 0xbb67ae8584caa73bL;
    private static final long STATIC_VERTEX_1 = 0x3c6ef372fe94f82bL;
    private static final long STATIC_VERTEX_2 = 0xa54ff53a5f1d36f1L;
    private static final long STATIC_VERTEX_3 = 0x510e527fade682d1L;
    private static final long QUAD_SLOT_0 = 0x9b05688c2b3e6c1fL;
    private static final long QUAD_SLOT_1 = 0x1f83d9abfb41bd6bL;
    private static final long QUAD_SLOT_2 = 0x5be0cd19137e2179L;
    private static final long QUAD_SLOT_3 = 0xcbbb9d5dc1059ed8L;
    private static final long PART_HASH_SCHEMA = 0x629a292a367cd507L;

    // 记录正在提交的烘焙四边形，以便在原对象上缓存静态摘要。
    private final SingletonCuboidIterator singletonCuboidIterator = new SingletonCuboidIterator();
    private int pendingBakedQuadStart = NO_VERTICES;
    private BakedQuadStaticGeometryCache pendingBakedQuadCache;
    private int[] pendingBakedQuadVertexData;

    private final int[] partStart = new int[MAX_PARTS];
    private final int[] partVertexCount = new int[MAX_PARTS];
    private final int[] partBone = new int[MAX_PARTS];
    private final long[] partHash = new long[MAX_PARTS];
    private int parts = 0;
    private boolean partOpen = false;
    // 按四边形内的顶点位置维护四条独立的哈希计算链。
    private long lane0, lane1, lane2, lane3;
    private int layerIndex = 0;
    // 提交时以长方体的对象标识作为缓存键，其他来源的部件记录为空。
    private final ModelPart.Polygon[][] partSides = new ModelPart.Polygon[MAX_PARTS][];
    /** 记下绘制长方体时使用的图集精灵。同一长方体可能使用多个精灵，重建网格时需要其 UV 范围。 */
    private final TextureAtlasSprite[] partSprite = new TextureAtlasSprite[MAX_PARTS];
    private final int[] partTint = new int[MAX_PARTS];
    /** 部件所属的方块物品地形层，其他部件使用上下文的无所属标记。 */
    private final int[] partBlockItemLayer = new int[MAX_PARTS];
    /** 是否来自已熄灭的手持物品，用于控制材质的自发光。 */
    private final boolean[] partDoused = new boolean[MAX_PARTS];
    /** 超过整张物品的顶点预算时，保留原版整面及其透明度测试。外壳只能沿法线加厚。 */
    private final int[] partCardFace = new int[MAX_PARTS];
    /** 提供者持有的接收器在四边形或三角带闭合时记录刚性部件，重建网格的临时接收器只需展开顶点。 */
    private boolean recordParts;

    public RemixCapturingConsumer(ResourceLocation textureId, boolean recordParts) {
        this(textureId, recordParts, EntityTopology.QUADS, false);
    }

    public RemixCapturingConsumer(ResourceLocation textureId, boolean recordParts,
                                  EntityTopology topology,
                                  boolean transientGeometry) {
        this.recordParts = recordParts;
        this.textureId = textureId;
        this.topology = topology;
        this.transientGeometry = transientGeometry;
    }

    /** 从池中取出接收器并初始化新图层，调用前必须先清理。 */
    public void reinit(ResourceLocation textureId, boolean recordParts,
                       EntityTopology topology,
                       boolean transientGeometry) {
        this.recordParts = recordParts;
        this.textureId = textureId;
        this.topology = topology;
        this.transientGeometry = transientGeometry;
        this.projectedTileBlocks = 0;
    }

    /** 将顶点投影到所在面的坐标平面。用方块原点补全局部位置，每隔 tileBlocks 格重复，竖直面高度采用 sideHeightBlocks。相邻方块连续采样，直至下次初始化。 */
    void projectTexcoords(int tileBlocks, int sideHeightBlocks,
                          int originX, int originY, int originZ) {
        this.projectedTileBlocks = tileBlocks;
        this.projectedSideHeightBlocks = sideHeightBlocks;
        this.projectedOriginX = originX;
        this.projectedOriginY = originY;
        this.projectedOriginZ = originZ;
    }

    // 骨骼检测。

    /** 当前姿态不同于上次记录时，将其注册为新骨骼。 */
    private int detectBoneChange(Matrix4f currentPose) {
        EntityRenderContext ctx = EntityRenderContext.get();
        if (!lastPoseValid || !lastPose.equals(currentPose)) {
            ctx.pushBone(currentPose);
            lastPose.set(currentPose);
            lastPoseValid = true;
        }
        return ctx.currentBoneIndex();
    }

    /** 通过本接收器登记长方体枢轴并同步姿态缓存。绕过这一步会让其他四边形误用长方体的骨骼索引而合并到同一部件。 */
    public int beginCuboid(Matrix4f pose) {
        int boneIndex = EntityRenderContext.get().pushBone(pose);
        lastPose.set(pose);
        lastPoseValid = true;
        return boneIndex;
    }

    // 接收顶点位置。

    /** 保留姿态变换之前的顶点坐标，用骨骼记录实际姿态。 */
    @Override
    public RemixCapturingConsumer addVertex(PoseStack.Pose matrix, float x, float y, float z) {
        beginVertex(detectBoneChange(matrix.pose()));
        vx = x; vy = y; vz = z;
        return this;
    }

    /** 按局部几何与骨骼变换记录直接用矩阵绘制的四边形，包括手持地图的底色、像素和标记。 */
    @Override
    public RemixCapturingConsumer addVertex(Matrix4f matrix, float x, float y, float z) {
        beginVertex(detectBoneChange(matrix));
        vx = x; vy = y; vz = z;
        return this;
    }

    @Override
    public RemixCapturingConsumer addVertex(float x, float y, float z) {
        beginVertex(-1);
        vx = x; vy = y; vz = z;
        return this;
    }

    // 接收顶点颜色。

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        vColor = ((alpha & 0xFF) << 24) | ((red & 0xFF) << 16) |
                 ((green & 0xFF) << 8) | (blue & 0xFF);
        return this;
    }

    @Override
    public VertexConsumer setColor(float red, float green, float blue, float alpha) {
        return setColor((int)(red * 255), (int)(green * 255),
                     (int)(blue * 255), (int)(alpha * 255));
    }

    @Override
    public VertexConsumer setColor(int argb) {
        vColor = argb;
        return this;
    }

    // 接收纹理坐标。

    @Override
    public VertexConsumer setUv(float u, float v) {
        vu = u; vv = v;
        return this;
    }

    // 接收叠加层。

    @Override
    public VertexConsumer setUv1(int u, int v) {
        vOverlay = ((v & 0xFFFF) << 16) | (u & 0xFFFF);
        return this;
    }

    @Override
    public VertexConsumer setOverlay(int uv) {
        vOverlay = uv;
        return this;
    }

    // 接收光照。

    @Override
    public VertexConsumer setUv2(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setLight(int uv) {
        return this;
    }

    // 接收法线。

    /** 法线与位置同处局部空间，二者通过实例变换一起转到目标姿态。 */
    @Override
    public VertexConsumer setNormal(PoseStack.Pose matrix, float x, float y, float z) {
        return setNormal(x, y, z);
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        recordNormal(x, y, z);
        finalizeVertex();
        return this;
    }

    // 完成当前顶点的采集。

    private void beginVertex(int boneIndex) {
        flushOpenVertex();
        vertexOpen = true;
        explicitNormal = false;
        currentVertexBoneIndex = boneIndex;
        vnx = 0.0f; vny = 0.0f; vnz = 1.0f;
        vu = 0.0f; vv = 0.0f;
        vColor = initialVertexColor();
        vOverlay = OverlayTexture.NO_OVERLAY;
    }

    protected final void recordNormal(float x, float y, float z) {
        vnx = x; vny = y; vnz = z;
        explicitNormal = true;
    }

    protected final void flushOpenVertex() {
        if (vertexOpen) {
            finalizeVertex();
        }
    }

    public void finishOpenVertex() {
        flushOpenVertex();
        closeOpenPart();
    }

    private void finalizeVertex() {
        if (!vertexOpen) return;
        if (vertexCount >= MAX_VERTICES) {
            resetOpenVertexState();
            return;
        }

        int i = vertexCount++;
        int boneIndex = currentVertexBoneIndex;

        px[i] = vx; py[i] = vy; pz[i] = vz;
        this.nx[i] = vnx; this.ny[i] = vny; this.nz[i] = vnz;
        this.tu[i] = vu; this.tv[i] = vv;
        colors[i] = applyEntityOverlay(vColor, vOverlay);
        boneIndices[i] = boneIndex;
        texcoordBoundsMin[i] = 0;
        texcoordBoundsMax[i] = 0;
        generatedNormals[i] = !explicitNormal;

        if (topology == EntityTopology.TRIANGLE_STRIP) {
            closeStripIfReady(i);
            applyGeneratedStripNormalIfReady(i);
        } else {
            applyGeneratedQuadNormalIfReady(i);
            applyProjectedTexcoordsIfReady(i);
            applyQuadTexcoordBoundsIfReady(i);
            closeQuadIfReady(i);
        }
        resetOpenVertexState();
    }

    private void resetOpenVertexState() {
        vertexOpen = false;
        explicitNormal = false;
        currentVertexBoneIndex = -1;
        vColor = initialVertexColor();
        vOverlay = OverlayTexture.NO_OVERLAY;
    }

    /** 此行之前为红色受伤效果，其余为白色闪光效果。 */
    private static final int OVERLAY_HURT_ROWS = 8;
    /** 受伤叠加层的透明通道值，范围为 0 至 255。 */
    private static final int OVERLAY_HURT_ALPHA = 178;
    /** 叠加纹理的最大列号，同时限定白色闪光的渐变范围。 */
    private static final int OVERLAY_MAX_U = 15;
    /** 白色闪光沿渐变降低的不透明度比例。 */
    private static final float OVERLAY_WHITE_RAMP = 0.75f;
    private static final int OPAQUE = 255;

    /** 把原版 16×16 叠加纹理的颜色混入 ARGB。原版先采样再混合，Remix 没有逐顶点叠加层，只能先混合顶点颜色再调制纹理。深色纹理上的闪光会偏暗。 */
    public static int applyEntityOverlay(int argbColor, int packedOverlay) {
        if (packedOverlay == OverlayTexture.NO_OVERLAY) {
            return argbColor;
        }

        int u = Math.clamp(packedOverlay & 0xFFFF, 0, OVERLAY_MAX_U);
        int v = (packedOverlay >>> 16) & 0xFFFF;

        int overlayGreen;
        int overlayBlue;
        int overlayAlpha;
        if (v < OVERLAY_HURT_ROWS) {
            overlayGreen = 0;
            overlayBlue = 0;
            overlayAlpha = OVERLAY_HURT_ALPHA;
        } else {
            overlayGreen = OPAQUE;
            overlayBlue = OPAQUE;
            overlayAlpha = (int) ((1.0f - (float) u / OVERLAY_MAX_U * OVERLAY_WHITE_RAMP) * OPAQUE);
        }
        if (overlayAlpha >= OPAQUE) {
            return argbColor;
        }

        return (argbColor & 0xFF000000)
                | (mixOverlayChannel(OPAQUE, (argbColor >> 16) & 0xFF, overlayAlpha) << 16)
                | (mixOverlayChannel(overlayGreen, (argbColor >> 8) & 0xFF, overlayAlpha) << 8)
                | mixOverlayChannel(overlayBlue, argbColor & 0xFF, overlayAlpha);
    }

    /** 对单通道执行 GLSL 的 mix(overlay, base, alpha)，透明通道以 255 为满值。 */
    private static int mixOverlayChannel(int overlay, int base, int alpha) {
        return (overlay * (OPAQUE - alpha) + base * alpha + OPAQUE / 2) / OPAQUE;
    }

    /** 用三角带当前顶点构成的三角形计算法线。相邻三角形共享两个顶点。 */
    private void applyGeneratedStripNormalIfReady(int lastVertexIndex) {
        int stripStart = openStripStart();
        int inStrip = lastVertexIndex - stripStart;
        if (inStrip < 2 || !generatedNormals[lastVertexIndex]) return;

        int a = lastVertexIndex - 2;
        int b = lastVertexIndex - 1;
        // 奇数三角形绕序相反，交换前两个顶点以统一朝向。
        if ((inStrip & 1) == 1) {
            int swap = a;
            a = b;
            b = swap;
        }

        float ex = px[b] - px[a], ey = py[b] - py[a], ez = pz[b] - pz[a];
        float fx = px[lastVertexIndex] - px[a];
        float fy = py[lastVertexIndex] - py[a];
        float fz = pz[lastVertexIndex] - pz[a];
        float fnx = ey * fz - ez * fy;
        float fny = ez * fx - ex * fz;
        float fnz = ex * fy - ey * fx;
        float len = (float) Math.sqrt(fnx * fnx + fny * fny + fnz * fnz);
        if (len <= 0.000001f) return;

        fnx /= len;
        fny /= len;
        fnz /= len;

        int first = inStrip == 2 ? stripStart : lastVertexIndex;
        for (int i = first; i <= lastVertexIndex; i++) {
            if (generatedNormals[i]) {
                nx[i] = fnx;
                ny[i] = fny;
                nz[i] = fnz;
            }
        }
    }

    /** 查找当前顶点所在三角带的起点，不跨越部件边界。 */
    private int openStripStart() {
        return partOpen ? partStart[parts] : 0;
    }

    private void applyGeneratedQuadNormalIfReady(int lastVertexIndex) {
        if ((lastVertexIndex & 3) != 3) return;

        int start = lastVertexIndex - 3;
        if (!generatedNormals[start]
                && !generatedNormals[start + 1]
                && !generatedNormals[start + 2]
                && !generatedNormals[start + 3]) {
            return;
        }

        // 与 RemixEntitySubmitter.buildSurface 使用的索引绕序一致，分别为 0、2、1 和 0、3、2。
        float ax = px[start + 2] - px[start];
        float ay = py[start + 2] - py[start];
        float az = pz[start + 2] - pz[start];
        float bx = px[start + 1] - px[start];
        float by = py[start + 1] - py[start];
        float bz = pz[start + 1] - pz[start];

        float fnx = ay * bz - az * by;
        float fny = az * bx - ax * bz;
        float fnz = ax * by - ay * bx;
        float len = (float) Math.sqrt(fnx * fnx + fny * fny + fnz * fnz);
        if (len <= 0.000001f) return;

        fnx /= len;
        fny /= len;
        fnz /= len;

        for (int i = start; i <= lastVertexIndex; i++) {
            if (generatedNormals[i]) {
                nx[i] = fnx;
                ny[i] = fny;
                nz[i] = fnz;
            }
        }
    }

    /** 启用投影时，按结束顶点定位四边形，并沿主轴平面生成坐标，避免跨面时图像镜像翻转。 */
    private void applyProjectedTexcoordsIfReady(int lastVertexIndex) {
        if (projectedTileBlocks == 0 || (lastVertexIndex & 3) != 3) return;

        int start = lastVertexIndex - 3;
        float spreadX = spread(px, start);
        float spreadY = spread(py, start);
        float spreadZ = spread(pz, start);
        int tile = projectedTileBlocks;
        int sideHeight = projectedSideHeightBlocks;
        for (int i = start; i <= lastVertexIndex; i++) {
            if (spreadY <= spreadX && spreadY <= spreadZ) {
                // 顶面的 U 向东、V 向北。底面的 U 向东、V 向南。
                boolean up = py[start] > 0.5f;
                tu[i] = projectedCoordinate(projectedOriginX, px[i], tile, true);
                tv[i] = projectedCoordinate(projectedOriginZ, pz[i], tile, !up);
            } else if (spreadX <= spreadZ) {
                // 东面的 U 向北，西面的 U 向南。V 均向上。
                boolean east = px[start] > 0.5f;
                tu[i] = projectedCoordinate(projectedOriginZ, pz[i], tile, !east);
                tv[i] = projectedCoordinate(projectedOriginY, py[i], sideHeight, true);
            } else {
                // 南面的 U 向东，北面的 U 向西。V 均向上。
                boolean south = pz[start] > 0.5f;
                tu[i] = projectedCoordinate(projectedOriginX, px[i], tile, south);
                tv[i] = projectedCoordinate(projectedOriginY, py[i], sideHeight, true);
            }
        }
    }

    private static float spread(float[] axis, int start) {
        float min = Math.min(Math.min(axis[start], axis[start + 1]), Math.min(axis[start + 2], axis[start + 3]));
        float max = Math.max(Math.max(axis[start], axis[start + 1]), Math.max(axis[start + 2], axis[start + 3]));
        return max - min;
    }

    /** 将方块在重复周期中的位置与块内小数坐标相加，避免大坐标下丢失精度。 */
    static float projectedCoordinate(int origin, float local, int tileBlocks, boolean ascending) {
        if (!ascending) {
            // 将 -(origin + local) 拆成整格和格内偏移。
            origin = -origin - 1;
            local = 1.0f - local;
        }
        return (Math.floorMod(origin, tileBlocks) + local) / tileBlocks;
    }

    /** 源渲染器没有显式提供精灵边界时，为视差遮蔽映射生成每个四边形的 UV 范围。 */
    private void applyQuadTexcoordBoundsIfReady(int lastVertexIndex) {
        if ((lastVertexIndex & 3) != 3) return;

        int start = lastVertexIndex - 3;
        for (int i = start; i <= lastVertexIndex; i++) {
            if (texcoordBoundsMin[i] != 0 || texcoordBoundsMax[i] != 0) {
                // 烘焙四边形已提供精确的精灵边界。
                return;
            }
        }

        float minU = Float.POSITIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        for (int i = start; i <= lastVertexIndex; i++) {
            minU = Math.min(minU, tu[i]);
            minV = Math.min(minV, tv[i]);
            maxU = Math.max(maxU, tu[i]);
            maxV = Math.max(maxV, tv[i]);
        }

        if (!Float.isFinite(minU) || !Float.isFinite(minV)
                || !Float.isFinite(maxU) || !Float.isFinite(maxV)
                || maxU <= minU || maxV <= minV) {
            return;
        }

        int packedMin = HardcodedVertex.packHalf2x16(minU, minV);
        int packedMax = HardcodedVertex.packHalf2x16(maxU, maxV);
        for (int i = start; i <= lastVertexIndex; i++) {
            texcoordBoundsMin[i] = packedMin;
            texcoordBoundsMax[i] = packedMax;
        }
    }

    // 捕获物品和烘焙模型实体的四边形。

    // 四顶点重载使用的暂存数组。下层重载会立即消费，不会保存引用。
    private final float[] quadUnitBrightness = {1.0f, 1.0f, 1.0f, 1.0f};
    private final int[] quadLightScratch = new int[4];
    private final int[] quadColors = new int[4];
    private final int[] cornerX = new int[4];
    private final int[] cornerY = new int[4];
    private final float[] cornerU = new float[4];
    private final float[] cornerV = new float[4];

    /** 复用缓冲区，避免原版默认实现为每个四边形创建两个数组。 */
    @Override
    public void putBulkData(PoseStack.Pose matrixEntry, BakedQuad quad,
                     float red, float green, float blue, float alpha, int light, int overlay) {
        quadLightScratch[0] = light;
        quadLightScratch[1] = light;
        quadLightScratch[2] = light;
        quadLightScratch[3] = light;
        this.putBulkData(matrixEntry, quad, quadUnitBrightness, red, green, blue, alpha,
                quadLightScratch, overlay, false);
    }

    /** 将物品动画保存为骨骼变换，共享局部空间网格。普通平面物品按不透明像素分割正反面及侧壁，避免光线穿过透明像素后跳过紧邻的火焰等几何。透明玻璃依靠材质折射，保留完整平面。 */
    @Override
    public void putBulkData(PoseStack.Pose matrixEntry, BakedQuad quad, float[] brightnesses,
                     float red, float green, float blue, float alpha, int[] lights, int overlay,
                     boolean colorize) {
        // 整个面的姿态相同，仅解析一次枢轴。
        int quadBoneIndex = detectBoneChange(matrixEntry.pose());

        int[] vd = quad.getVertices();
        int boundsMin = 0;
        int boundsMax = 0;
        if (quad.getSprite() != null) {
            boundsMin = HardcodedVertex.packHalf2x16(quad.getSprite().getU0(), quad.getSprite().getV0());
            boundsMax = HardcodedVertex.packHalf2x16(quad.getSprite().getU1(), quad.getSprite().getV1());
        }

        // 四个顶点共用面法线，读取首顶点偏移量 7 的打包值。
        int pn = vd[7];
        float fnx = (byte)(pn & 0xFF) / 127f;
        float fny = (byte)((pn >> 8) & 0xFF) / 127f;
        float fnz = (byte)((pn >> 16) & 0xFF) / 127f;
        if (fnx * fnx + fny * fny + fnz * fnz < 0.01f) {
            // 法线为空时，用两条边的叉积计算。
            float x0 = Float.intBitsToFloat(vd[0]),  y0 = Float.intBitsToFloat(vd[1]),  z0 = Float.intBitsToFloat(vd[2]);
            float x1 = Float.intBitsToFloat(vd[8]),  y1 = Float.intBitsToFloat(vd[9]),  z1 = Float.intBitsToFloat(vd[10]);
            float x2 = Float.intBitsToFloat(vd[16]), y2 = Float.intBitsToFloat(vd[17]), z2 = Float.intBitsToFloat(vd[18]);
            float ex = x1-x0, ey = y1-y0, ez = z1-z0;
            float fx = x2-x0, fy = y2-y0, fz = z2-z0;
            fnx = ey*fz - ez*fy; fny = ez*fx - ex*fz; fnz = ex*fy - ey*fx;
            float len = (float) Math.sqrt(fnx*fnx + fny*fny + fnz*fnz);
            if (len > 0f) { fnx /= len; fny /= len; fnz /= len; }
        }

        // 先提交尚未闭合的流式顶点，确保顶点计数对应本四边形的起点。
        flushOpenVertex();
        int quadStart = vertexCount;
        for (int v = 0; v < 4; v++) {
            quadColors[v] = bakedQuadVertexColor(vd, v, brightnesses, red, green, blue, alpha, overlay, colorize);
        }
        boolean cardFace = isFullCardFace(vd, quad.getDirection());
        if (quad.getSprite() != null && (cardFace || ItemCard.isSide(vd, quad.getDirection()))
                && EntityRenderContext.get().getBlockItemLayer() != BlockTextureManager.L_GLASS) {
            TextureAtlasSprite sprite = quad.getSprite();
            ItemCard card = CARDS.computeIfAbsent(sprite.contents(), ItemCard::bake);
            if (card != ItemCard.ORIGINAL) {
                if (cardFace) {
                    emitCardFaceRects(vd, card.faces, sprite.contents(), quadColors,
                            fnx, fny, fnz, boundsMin, boundsMax, quadBoneIndex);
                    return;
                }
                int[] runs = card.wall(vd, quad.getDirection(), sprite);
                if (runs != null && runs.length > 2) {
                    emitCardWall(vd, runs, card, quad.getDirection().getAxis() == Direction.Axis.Y,
                            fnx, fny, fnz, boundsMin, boundsMax, quadBoneIndex);
                    return;
                }
            }
        }
        if (quad instanceof BakedQuadStaticGeometryCache cache) {
            pendingBakedQuadStart = vertexCount;
            pendingBakedQuadCache = cache;
            pendingBakedQuadVertexData = vd;
        }
        try {
            for (int v = 0; v < 4; v++) {
                int off = v * 8;
                acceptModelSpaceVertex(
                        Float.intBitsToFloat(vd[off]), Float.intBitsToFloat(vd[off + 1]),
                        Float.intBitsToFloat(vd[off + 2]), quadColors[v],
                        Float.intBitsToFloat(vd[off + 4]), Float.intBitsToFloat(vd[off + 5]),
                        fnx, fny, fnz, boundsMin, boundsMax, quadBoneIndex);
            }
            if (cardFace) markCardFace(quadStart);
        } finally {
            pendingBakedQuadStart = NO_VERTICES;
            pendingBakedQuadCache = null;
            pendingBakedQuadVertexData = null;
        }
    }

    /** 按原版顺序将亮度、着色和可选的烘焙顶点颜色相乘，再应用实体叠加效果。 */
    private int bakedQuadVertexColor(int[] vd, int v, float[] brightnesses,
                                     float red, float green, float blue, float alpha,
                                     int overlay, boolean colorize) {
        float br = (brightnesses != null && v < brightnesses.length) ? brightnesses[v] : 1f;
        int vc = vd[v * 8 + 3];
        int fr, fg, fb;
        if (colorize) {
            // 烘焙颜色采用 0xAABBGGRR 顺序。
            fr = Math.min(255, (int) ((vc & 0xFF) * br * red));
            fg = Math.min(255, (int) (((vc >> 8) & 0xFF) * br * green));
            fb = Math.min(255, (int) (((vc >> 16) & 0xFF) * br * blue));
        } else {
            fr = Math.min(255, (int) (br * red * 255.0f));
            fg = Math.min(255, (int) (br * green * 255.0f));
            fb = Math.min(255, (int) (br * blue * 255.0f));
        }
        int fa = Math.min(255, (int) (alpha * 255.0f));
        return applyEntityOverlay((fa << 24) | (fr << 16) | (fg << 8) | fb, overlay);
    }

    /** 判断是否为原版平面物品的完整正面或背面。坐标都是十六分之一的倍数，可精确比较所在平面及四个角。 */
    static boolean isFullCardFace(int[] vertexData, Direction face) {
        if (face != Direction.NORTH && face != Direction.SOUTH) return false;
        float plane = Float.intBitsToFloat(vertexData[2]);
        if (plane != CARD_FRONT_Z && plane != CARD_BACK_Z) return false;
        int corners = 0;
        for (int v = 0; v < 4; v++) {
            int off = v * 8;
            float x = Float.intBitsToFloat(vertexData[off]);
            float y = Float.intBitsToFloat(vertexData[off + 1]);
            float z = Float.intBitsToFloat(vertexData[off + 2]);
            if ((x != 0f && x != 1f) || (y != 0f && y != 1f) || z != plane) return false;
            corners |= 1 << ((x == 0f ? 0 : 1) + (y == 0f ? 0 : 2));
        }
        return corners == 0b1111;
    }

    /** 沿原侧壁的纹理坐标裁切，保留四角的绕序、法线和深度方向的采样位置。 */
    private void emitCardWall(int[] vd, int[] runs, ItemCard card, boolean horizontal,
                              float nx, float ny, float nz, int boundsMin, int boundsMax, int bone) {
        for (int run = 0; run < runs.length; run += 2) {
            for (int v = 0; v < 4; v++) {
                int offset = 8 * v;
                int axis = horizontal ? 0 : 1;
                int other = 8 * ((v + 1) % 4);
                if (vd[other + axis] == vd[offset + axis]) other = 8 * ((v + 3) % 4);
                float from = Float.intBitsToFloat(vd[offset + axis]);
                float to = Float.intBitsToFloat(vd[other + axis]);
                int end = (from < to) == horizontal ? 0 : 1;
                float u = Float.intBitsToFloat(vd[offset + 4]);
                float v0 = Float.intBitsToFloat(vd[offset + 5]);
                float du = Float.intBitsToFloat(vd[other + 4]) - u;
                float dv = Float.intBitsToFloat(vd[other + 5]) - v0;
                int edge = runs[run + end];
                float position = horizontal ? cardX(edge, card.width) : cardY(edge, card.height);
                float t = (position - from) / (to - from);
                acceptModelSpaceVertex(horizontal ? position : Float.intBitsToFloat(vd[offset]),
                        horizontal ? Float.intBitsToFloat(vd[offset + 1]) : position,
                        Float.intBitsToFloat(vd[offset + 2]), quadColors[v], u + t * du, v0 + t * dv,
                        nx, ny, nz, boundsMin, boundsMax, bone);
            }
        }
    }

    /** 按行扫描不透明像素区间，相邻两行区间完全一致时合并。每个矩形保存 x0、y0、x1、y1，右下边界不包含在内，超出预算返回空值。 */
    static int[] opaqueRects(boolean[] opaque, int w, int h, int maxRects) {
        IntArrayList rects = new IntArrayList();
        int previousRow = -1;
        int previousRuns = -1;
        for (int y = 0; y < h; y++) {
            int rowStart = rects.size();
            int x = 0;
            while (x < w) {
                if (!opaque[y * w + x]) {
                    x++;
                    continue;
                }
                int runStart = x;
                while (x < w && opaque[y * w + x]) x++;
                rects.add(runStart);
                rects.add(y);
                rects.add(x);
                rects.add(y + 1);
            }
            int runs = (rects.size() - rowStart) / 4;
            if (runs == previousRuns && sameRuns(rects, previousRow, rowStart, runs)) {
                for (int run = 0; run < runs; run++) rects.set(previousRow + run * 4 + 3, y + 1);
                rects.size(rowStart);
            } else {
                previousRow = rowStart;
                previousRuns = runs;
            }
            if (rects.size() / 4 > maxRects) return null;
        }
        return rects.toIntArray();
    }

    private static boolean sameRuns(IntArrayList rects, int rowA, int rowB, int runs) {
        for (int run = 0; run < runs; run++) {
            int a = rowA + run * 4;
            int b = rowB + run * 4;
            if (rects.getInt(a) != rects.getInt(b) || rects.getInt(a + 2) != rects.getInt(b + 2)) return false;
        }
        return true;
    }

    /** 按原版生成器的运算顺序求像素边缘横坐标，保证侧壁与正面共用相同的浮点位置。 */
    static float cardX(int edge, int size) {
        return (edge * (16.0f / size)) / 16.0f;
    }

    /** 从顶端第零行开始计算像素边缘的纵坐标。 */
    static float cardY(int edge, int size) {
        return (16.0f - edge * (16.0f / size)) / 16.0f;
    }

    /** 每个不透明矩形生成一个四边形，保留原始绕序，并从原面插值 UV，背面的镜像关系保持不变。 */
    private void emitCardFaceRects(int[] vd, int[] rects, SpriteContents contents, int[] colors,
                                   float nx, float ny, float nz, int boundsMin, int boundsMax, int bone) {
        int w = contents.width();
        int h = contents.height();
        float z = Float.intBitsToFloat(vd[2]);
        for (int v = 0; v < 4; v++) {
            int off = v * 8;
            int cx = Float.intBitsToFloat(vd[off]) == 0f ? 0 : 1;
            int cy = Float.intBitsToFloat(vd[off + 1]) == 0f ? 0 : 1;
            cornerX[v] = cx;
            cornerY[v] = cy;
            cornerU[cy * 2 + cx] = Float.intBitsToFloat(vd[off + 4]);
            cornerV[cy * 2 + cx] = Float.intBitsToFloat(vd[off + 5]);
        }
        for (int r = 0; r < rects.length; r += 4) {
            float x0 = cardX(rects[r], w);
            float x1 = cardX(rects[r + 2], w);
            float top = cardY(rects[r + 1], h);
            float bottom = cardY(rects[r + 3], h);
            for (int v = 0; v < 4; v++) {
                float x = cornerX[v] == 0 ? x0 : x1;
                float y = cornerY[v] == 0 ? bottom : top;
                acceptModelSpaceVertex(x, y, z, colors[v], bilinear(cornerU, x, y), bilinear(cornerV, x, y),
                        nx, ny, nz, boundsMin, boundsMax, bone);
            }
        }
    }

    /** 在物品坐标 (x, y) 处双线性插值，四角下标为 cy × 2 + cx。 */
    private static float bilinear(float[] corner, float x, float y) {
        return (1f - x) * (1f - y) * corner[0] + x * (1f - y) * corner[1]
                + (1f - x) * y * corner[2] + x * y * corner[3];
    }

    /** 仅当整个正面或背面成功写入当前部件时，记录其起始顶点。 */
    private void markCardFace(int quadStart) {
        if (!partOpen || partCardFace[parts] != NO_VERTICES) return;
        if (vertexCount != quadStart + VERTICES_PER_QUAD
                || partStart[parts] + partVertexCount[parts] != vertexCount) return;
        partCardFace[parts] = quadStart;
    }

    // 由长方体混入代码注入模型空间的顶点。

    /** 接收变换前的模型顶点，为刚性网格池保留稳定的局部几何。调用方已解析枢轴索引。 */
    public void acceptModelSpaceVertex(float x, float y, float z, int color,
                                        float u, float v,
                                        float nx, float ny, float nz,
                                        int boneIndex) {
        acceptModelSpaceVertex(x, y, z, color, u, v, nx, ny, nz, 0, 0, boneIndex);
    }

    public void acceptModelSpaceVertex(float x, float y, float z, int color,
                                        float u, float v,
                                        float nx, float ny, float nz,
                                        int boundsMin, int boundsMax,
                                        int boneIndex) {
        flushOpenVertex();
        if (vertexCount >= MAX_VERTICES) return;

        int i = vertexCount++;
        // 调用方为每个长方体或四边形解析一次骨骼索引，避免逐顶点读取线程上下文。

        px[i] = x; py[i] = y; pz[i] = z;
        this.nx[i] = nx; this.ny[i] = ny; this.nz[i] = nz;
        tu[i] = u; tv[i] = v;
        colors[i] = color;
        boneIndices[i] = boneIndex;
        texcoordBoundsMin[i] = boundsMin;
        texcoordBoundsMax[i] = boundsMax;
        generatedNormals[i] = false;
        applyQuadTexcoordBoundsIfReady(i);
        closeQuadIfReady(i);
    }


    /** 将以指定顶点结束的完整四边形并入刚性部件。先完成法线和纹理范围，再计算几何哈希，四个顶点的枢轴必须一致。 */
    private void closeQuadIfReady(int lastVertexIndex) {
        if (!recordParts || (lastVertexIndex & 3) != 3) return;

        int start = lastVertexIndex - 3;
        int bone = boneIndices[start];
        if (boneIndices[start + 1] != bone
                || boneIndices[start + 2] != bone
                || boneIndices[start + 3] != bone) {
            closeOpenPart();
            return;
        }

        if (partOpen && partBone[parts] == bone
                && partStart[parts] + partVertexCount[parts] == start) {
            partVertexCount[parts] += 4;
        } else {
            closeOpenPart();
            if (parts >= MAX_PARTS) return;
            partStart[parts] = start;
            partVertexCount[parts] = 4;
            partBone[parts] = bone;
            partSides[parts] = null;
            partSprite[parts] = null;
            EntityRenderContext context = EntityRenderContext.get();
            partBlockItemLayer[parts] = context.getBlockItemLayer();
            partDoused[parts] = context.isHeldItemDoused();
            partCardFace[parts] = NO_VERTICES;
            lane0 = FNV_OFFSET; lane1 = FNV_OFFSET; lane2 = FNV_OFFSET; lane3 = FNV_OFFSET;
            partOpen = true;
        }
        foldQuad(start);
    }

    /** 延长当前三角带部件或从新枢轴处开始下一段。三角带不能按四顶点切分。 */
    private void closeStripIfReady(int lastVertexIndex) {
        if (!recordParts) return;

        int bone = boneIndices[lastVertexIndex];
        if (partOpen && partBone[parts] == bone
                && partStart[parts] + partVertexCount[parts] == lastVertexIndex) {
            partVertexCount[parts]++;
            return;
        }

        closeOpenPart();
        if (parts >= MAX_PARTS) return;
        partStart[parts] = lastVertexIndex;
        partVertexCount[parts] = 1;
        partBone[parts] = bone;
        partSides[parts] = null;
        partSprite[parts] = null;
        // 流式三角带与烘焙物品无关，可直接使用固定的图层标记。
        partBlockItemLayer[parts] = EntityRenderContext.NO_BLOCK_ITEM;
        partDoused[parts] = false;
        partCardFace[parts] = NO_VERTICES;
        lane0 = FNV_OFFSET; lane1 = FNV_OFFSET; lane2 = FNV_OFFSET; lane3 = FNV_OFFSET;
        partOpen = true;
    }

    /** 合并四边形静态摘要和四个顶点颜色。位置、法线、UV 与边界固定不变，命中缓存时比对 32 个整数即可。每次绘制的着色可能不同，颜色单独计算。 */
    private void foldQuad(int start) {
        long staticHash;
        BakedQuadStaticGeometryCache cache = pendingBakedQuadCache;
        int[] bakedVertexData = pendingBakedQuadVertexData;
        int boundsMin = texcoordBoundsMin[start];
        int boundsMax = texcoordBoundsMax[start];
        if (start == pendingBakedQuadStart && cache != null
                && cache.rtxremix$matchesStaticGeometry(bakedVertexData,
                        boundsMin, boundsMax)) {
            staticHash = cache.rtxremix$getStaticGeometryHash();
        } else {
            staticHash = computeStaticQuadHash(start);
            if (start == pendingBakedQuadStart && cache != null) {
                cache.rtxremix$setStaticGeometryHash(staticHash, bakedVertexData,
                        boundsMin, boundsMax);
            }
        }

        lane0 = fold(fold(lane0, staticHash ^ QUAD_SLOT_0), colors[start]);
        lane1 = fold(fold(lane1, staticHash ^ QUAD_SLOT_1), colors[start + 1]);
        lane2 = fold(fold(lane2, staticHash ^ QUAD_SLOT_2), colors[start + 2]);
        lane3 = fold(fold(lane3, staticHash ^ QUAD_SLOT_3), colors[start + 3]);
    }

    private long computeStaticQuadHash(int start) {
        long vertex0 = foldStaticVertex(STATIC_VERTEX_0, start);
        long vertex1 = foldStaticVertex(STATIC_VERTEX_1, start + 1);
        long vertex2 = foldStaticVertex(STATIC_VERTEX_2, start + 2);
        long vertex3 = foldStaticVertex(STATIC_VERTEX_3, start + 3);
        long hash = fold(STATIC_QUAD_SCHEMA, vertex0);
        hash = fold(hash, vertex1);
        hash = fold(hash, vertex2);
        return fold(hash, vertex3);
    }

    private long foldStaticVertex(long hash, int i) {
        hash = fold(hash, Float.floatToIntBits(px[i]));
        hash = fold(hash, Float.floatToIntBits(py[i]));
        hash = fold(hash, Float.floatToIntBits(pz[i]));
        hash = fold(hash, Float.floatToIntBits(nx[i]));
        hash = fold(hash, Float.floatToIntBits(ny[i]));
        hash = fold(hash, Float.floatToIntBits(nz[i]));
        hash = fold(hash, Float.floatToIntBits(tu[i]));
        hash = fold(hash, Float.floatToIntBits(tv[i]));
        hash = fold(hash, texcoordBoundsMin[i]);
        return fold(hash, texcoordBoundsMax[i]);
    }

    private static long fold(long hash, long value) {
        hash ^= value;
        return hash * FNV_PRIME;
    }

    /** 合并各路哈希值与顶点数量，完成当前部件记录。 */
    private void closeOpenPart() {
        if (!partOpen) return;
        if (topology == EntityTopology.TRIANGLE_STRIP) {
            // 三角带后续顶点会补齐之前顶点的法线，因此在整段闭合后统一计算哈希。
            lane0 = FNV_OFFSET;
            int end = partStart[parts] + partVertexCount[parts];
            for (int i = partStart[parts]; i < end; i++) {
                lane0 = fold(foldStaticVertex(lane0, i), colors[i]);
            }
        }
        long hash = fold(FNV_OFFSET, PART_HASH_SCHEMA);
        hash = fold(hash, partVertexCount[parts]);
        hash = fold(hash, lane0);
        hash = fold(hash, lane1);
        hash = fold(hash, lane2);
        hash = fold(hash, lane3);
        partHash[parts] = hash;
        parts++;
        partOpen = false;
    }

    // 读取刚性部件记录。

    /** 此渲染层中已经完成的刚性部件数。 */
    public int getPartCount() { return parts; }

    public int getPartStart(int part) { return partStart[part]; }

    public int getPartVertexCount(int part) { return partVertexCount[part]; }

    public int getPartBone(int part) { return partBone[part]; }

    public long getPartHash(int part) { return partHash[part]; }

    /** 返回部件来源的长方体，其他来源返回空值。 */
    public ModelPart.Polygon[] getPartSides(int part) { return partSides[part]; }

    /** 返回长方体所用的精灵，未指定时返回空值。 */
    public TextureAtlasSprite getPartSprite(int part) { return partSprite[part]; }

    public int getPartTint(int part) { return partTint[part]; }

    /** 返回部件所属方块物品的地形层，非方块物品返回无所属标记。 */
    public int getPartBlockItemLayer(int part) { return partBlockItemLayer[part]; }

    /** 部件是否来自发光效果已熄灭的手持物品。 */
    @Override
    public boolean isPartDoused(int part) { return partDoused[part]; }

    /** 返回部件内第一个完整物品面的顶点位置，用于限制外壳偏移。 */
    public int cardFaceOfPartStartingAt(int start) {
        for (int part = 0; part < parts; part++) {
            if (partStart[part] == start) return partCardFace[part];
        }
        return NO_VERTICES;
    }


    /** 按对象标识记录刚性长方体，不立即展开顶点。在网格池命中时省去几何展开开销。 */
    public void acceptCuboid(ModelPart.Polygon[] sides, int color, Matrix4f pose, TextureAtlasSprite sprite) {
        int boneIndex = beginCuboid(pose);
        closeOpenPart();
        if (parts >= MAX_PARTS) return;
        partStart[parts] = NO_VERTICES;
        partVertexCount[parts] = sides.length * VERTICES_PER_QUAD;
        partBone[parts] = boneIndex;
        partSides[parts] = sides;
        partSprite[parts] = sprite;
        partTint[parts] = color;
        partHash[parts] = 0L;
        // 重放时无法重新读取原上下文，使用与原始捕获相同的固定值。
        partBlockItemLayer[parts] = EntityRenderContext.NO_BLOCK_ITEM;
        partDoused[parts] = false;
        partCardFace[parts] = NO_VERTICES;
        parts++;
    }

    /** 从快照还原长方体、精灵、颜色和骨骼，无需重新计算模型。 */
    public void replayCuboidPart(ModelPart.Polygon[] sides, int color, int boneIndex, TextureAtlasSprite sprite) {
        closeOpenPart();
        if (parts >= MAX_PARTS) return;
        partStart[parts] = NO_VERTICES;
        partVertexCount[parts] = sides.length * VERTICES_PER_QUAD;
        partBone[parts] = boneIndex;
        partSides[parts] = sides;
        partSprite[parts] = sprite;
        partTint[parts] = color;
        partHash[parts] = 0L;
        partBlockItemLayer[parts] = EntityRenderContext.NO_BLOCK_ITEM;
        partDoused[parts] = false;
        partCardFace[parts] = NO_VERTICES;
        parts++;
    }

    /** 仅在构建网格时展开长方体。若提供精灵，则将每个 UV 映射到对应的图集矩形，并以该矩形作为纹理边界。 */
    public void emitCuboidGeometry(ModelPart.Polygon[] sides, int color, int boneIndex, TextureAtlasSprite sprite) {
        emitCuboidGeometry(sides, color, boneIndex, sprite, 0f);
    }

    /** 沿法线偏移展开后的每个顶点，用于分离共面图层。 */
    public void emitCuboidGeometry(ModelPart.Polygon[] sides, int color, int boneIndex, TextureAtlasSprite sprite,
                                   float shellExpand) {
        for (ModelPart.Polygon quad : sides) {
            float qnx = quad.normal.x();
            float qny = quad.normal.y();
            float qnz = quad.normal.z();
            for (ModelPart.Vertex vertex : quad.vertices) {
                float u = sprite == null ? vertex.u : SpriteCoordinates.u(sprite, vertex.u);
                float v = sprite == null ? vertex.v : SpriteCoordinates.v(sprite, vertex.v);
                acceptModelSpaceVertex(
                        vertex.pos.x / 16f + qnx * shellExpand,
                        vertex.pos.y / 16f + qny * shellExpand,
                        vertex.pos.z / 16f + qnz * shellExpand,
                        color,
                        u, v,
                        qnx, qny, qnz,
                        boneIndex);
            }
        }
    }

    @Override
    public void emitCuboid(Object sides, int color, int boneIndex, Object sprite) {
        emitCuboidGeometry(
                (ModelPart.Polygon[]) sides, color, boneIndex, (TextureAtlasSprite) sprite);
    }

    @Override
    public void emitCuboid(
            Object sides,
            int color,
            int boneIndex,
            Object sprite,
            float shellExpand) {
        emitCuboidGeometry(
                (ModelPart.Polygon[]) sides,
                color,
                boneIndex,
                (TextureAtlasSprite) sprite,
                shellExpand);
    }

    /** 接收器当前是否绑定到正在进行的实体捕获。 */
    public boolean isRemixCaptureActive() {
        return EntityRenderContext.get().isRemixPass();
    }

    /** 为仅含一个长方体的不可变列表复用迭代器。 */
    public Iterator<ModelPart.Cube> acquireSingletonCuboidIterator(ModelPart.Cube cuboid) {
        return singletonCuboidIterator.tryReset(cuboid) ? singletonCuboidIterator : null;
    }

    private static final class SingletonCuboidIterator implements Iterator<ModelPart.Cube> {
        private ModelPart.Cube cuboid;

        boolean tryReset(ModelPart.Cube cuboid) {
            if (this.cuboid != null) return false;
            this.cuboid = cuboid;
            return true;
        }

        void clear() {
            cuboid = null;
        }

        @Override
        public boolean hasNext() {
            return cuboid != null;
        }

        @Override
        public ModelPart.Cube next() {
            ModelPart.Cube next = cuboid;
            if (next == null) throw new NoSuchElementException();
            cuboid = null;
            return next;
        }
    }

    /** 实体首次请求该图层的顺序，用于计算外壳偏移。 */
    public int getLayerIndex() { return layerIndex; }

    public void setLayerIndex(int layerIndex) { this.layerIndex = layerIndex; }

    /** 由提供者复用的捕获图层视图，参见 {@link RemixVertexConsumerProvider.CapturedLayer}。 */
    private final RemixVertexConsumerProvider.CapturedLayer capturedLayer = new RemixVertexConsumerProvider.CapturedLayer(this);

    RemixVertexConsumerProvider.CapturedLayer capturedLayer() { return capturedLayer; }
    // 读取顶点数据。

    public ResourceLocation getTextureId() { return textureId; }
    public EntityTopology getTopology() { return topology; }
    public boolean isTransientGeometry() { return transientGeometry; }
    public int getVertexCount() { return vertexCount; }

    public float[] getPx() { return px; }
    public float[] getPy() { return py; }
    public float[] getPz() { return pz; }
    public float[] getNx() { return nx; }
    public float[] getNy() { return ny; }
    public float[] getNz() { return nz; }
    public float[] getTu() { return tu; }
    public float[] getTv() { return tv; }
    public int[] getColors() { return colors; }
    public int[] getBoneIndices() { return boneIndices; }
    public int[] getTexcoordBoundsMin() { return texcoordBoundsMin; }
    public int[] getTexcoordBoundsMax() { return texcoordBoundsMax; }

    public void clear() {
        // 清零计数器之前释放已使用区间内的长方体引用，避免对象池长期保留旧模型。
        Arrays.fill(partSides, 0, Math.min(parts + 1, MAX_PARTS), null);
        Arrays.fill(partSprite, 0, Math.min(parts + 1, MAX_PARTS), null);
        pendingBakedQuadStart = NO_VERTICES;
        pendingBakedQuadCache = null;
        pendingBakedQuadVertexData = null;
        singletonCuboidIterator.clear();
        parts = 0;
        partOpen = false;
        vertexCount = 0;
        resetOpenVertexState();
        lastPoseValid = false;
    }
}
