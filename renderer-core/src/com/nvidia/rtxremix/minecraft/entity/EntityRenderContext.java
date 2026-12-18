/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线程局部状态中记录捕获边界和当前刚性支点。实体渲染分发器的注入点或 Remix 捕获阶段
 * 围绕一次原版绘制打开边界。边界可以嵌套，例如刷怪笼中的展示实体会与外层共享骨骼数据。
 * 只有最外层的 {@code begin} 才开始新一轮捕获。
 *
 * <p>顶点之间的姿态矩阵改变时，以 {@code pushBone} 为新支点分配变换索引。
 * 提交时将长方体或物品的局部网格与该实例变换配对，无须顶点形变或 Remix 蒙皮。
 */
public final class EntityRenderContext {

    private static final ThreadLocal<EntityRenderContext> CURRENT = ThreadLocal.withInitial(EntityRenderContext::new);

    /** 未绘制方块物品时返回的图层标记。 */
    public static final int NO_BLOCK_ITEM = -1;
    /** 物品捕获专用标记。染色玻璃、玻璃板与其他半透明方块共用地形层，仅第一人称模型需要区分。 */
    public static final int STAINED_GLASS_ITEM = -2;

    /** 第一人称模型的几何尺寸、光源和透射测量距离必须使用同一比例。 */
    public static final float VIEW_MODEL_SCALE = 0.1f;

    /** 已打开的捕获边界数量，大于零表示捕获仍在进行。 */
    private int depth;

    /** 本次是否为 Remix 捕获阶段。 */
    private boolean remixPass;

    /** 当前绘制的第一人称手，离开该路径后为空。 */
    private Object activeHand;
    /** 正在绘制手持物的实体，无持有者时为空。 */
    private Object heldItemHolder;
    private int blockItemLayer = NO_BLOCK_ITEM;
    private boolean heldItemDoused;

    /** 观察者眼睛在捕获空间中的位置，仅在已记录时有效。 */
    private final Vector3f eye = new Vector3f();
    private boolean eyeKnown;

    /** 当前骨骼索引计数器，随模型部件绘制推进。 */
    private int boneCounter;

    /** 当前捕获收集的刚性支点矩阵。复用已分配的矩阵，避免后续帧重复创建。 */
    private final List<Matrix4f> boneTransforms = new ArrayList<>();
    /** 与骨骼变换平行存储的左右手归属，使用现有枚举值。 */
    private final List<Object> transformHands = new ArrayList<>();
    private int bonePoolHighWater = 0;

    // 获取当前线程的上下文。

    public static EntityRenderContext get() {
        return CURRENT.get();
    }

    // 捕获生命周期。

    /** 开启捕获边界。仅最外层设置捕获模式、清除物品状态并重置骨骼计数，内层只增加深度。 */
    public void begin(boolean remixPass) {
        if (depth++ > 0) {
            return;
        }
        this.remixPass = remixPass;
        this.activeHand = null;
        this.heldItemHolder = null;
        this.blockItemLayer = NO_BLOCK_ITEM;
        this.heldItemDoused = false;
        this.eyeKnown = false;
        this.boneCounter = 0;
        // 保留预分配的矩阵对象，有效范围由本次捕获的骨骼数量限定。
    }

    /** 关闭最近一层捕获。最外层关闭时仍须保留骨骼数量，供调用者在分发器返回后读取。 */
    public void end() {
        if (depth == 0 || --depth > 0) {
            return;
        }
        closeCapture();
    }

    /** 无条件关闭所有捕获边界。所有者应在 finally 块调用，防止渲染异常跳过返回钩子后遗留捕获状态。 */
    public void reset() {
        depth = 0;
        closeCapture();
    }

    private void closeCapture() {
        this.remixPass = false;
        this.activeHand = null;
        this.heldItemHolder = null;
        this.blockItemLayer = NO_BLOCK_ITEM;
        this.heldItemDoused = false;
        this.eyeKnown = false;
    }

    /** 当前线程是否仍有未关闭的捕获边界。 */
    public boolean isActive() {
        return depth > 0;
    }

    /** 当前物品的地形材质编号或 {@link #STAINED_GLASS_ITEM}。非方块物品返回 {@link #NO_BLOCK_ITEM}。 */
    public int getBlockItemLayer() {
        return blockItemLayer;
    }

    public void setBlockItemLayer(int blockItemLayer) {
        this.blockItemLayer = blockItemLayer;
    }

    /** 手持物的发光部分是否已熄灭，熄灭后纹理本身也不应发光。 */
    public boolean isHeldItemDoused() {
        return heldItemDoused;
    }

    public void setHeldItemDoused(boolean heldItemDoused) {
        this.heldItemDoused = heldItemDoused;
    }

    /** 返回观察者在捕获空间中的眼睛位置；未提供时返回空值。 */
    public Vector3fc getEye() {
        return eyeKnown ? eye : null;
    }

    public void setEye(float x, float y, float z) {
        eye.set(x, y, z);
        eyeKnown = true;
    }

    // 骨骼跟踪。

    /** 按长方体遍历顺序登记刚性支点，保留当前变换，供随后写入的顶点引用。 */
    public int pushBone(Matrix4f pose) {
        int index = boneCounter++;
        if (index < boneTransforms.size()) {
            boneTransforms.get(index).set(pose);
            transformHands.set(index, activeHand);
        } else {
            // 只在当前捕获超过历史最大容量时扩容。
            boneTransforms.add(new Matrix4f(pose));
            transformHands.add(activeHand);
        }
        if (boneCounter > bonePoolHighWater) {
            bonePoolHighWater = boneCounter;
        }
        return index;
    }

    /** 返回最近登记的骨骼索引，顶点消费者据此检测骨骼切换并标记顶点。 */
    public int currentBoneIndex() {
        return boneCounter > 0 ? boneCounter - 1 : -1;
    }

    /** 将随后产生的第一人称骨骼变换归入指定的手。 */
    public void setActiveHand(Object hand) {
        activeHand = hand;
    }

    public void clearActiveHand() {
        activeHand = null;
    }

    /** 登记物品持有者，仅在当前手持物绘制范围内有效。 */
    public void setHeldItemHolder(Object holder) {
        heldItemHolder = holder;
    }

    public void clearHeldItemHolder() {
        heldItemHolder = null;
    }

    /** 返回当前物品持有者。使用手持姿态的展示实体没有真实持有者，返回空值。 */
    public Object getHeldItemHolder() {
        return heldItemHolder;
    }

    /** 查询指定捕获变换所属的第一人称手，无归属时返回空值。 */
    public Object handForTransform(int transformIndex) {
        return transformIndex >= 0 && transformIndex < boneCounter
                ? transformHands.get(transformIndex)
                : null;
    }

    // 查询接口。

    public boolean isRemixPass() {
        return remixPass;
    }

    public int getBoneCount() {
        return boneCounter;
    }

    /** 读取已收集的支点矩阵。有效期持续到下一次最外层捕获重新编号，只能访问当前有效的骨骼范围。 */
    public List<Matrix4f> getBoneTransforms() {
        return boneTransforms.subList(0, boneCounter);
    }

    /** 将本次捕获的骨骼矩阵写入容量足够的已有数组，否则扩容。调用者必须使用返回的数组。 */
    public float[] snapshotBoneTransforms(float[] reuse) {
        if (boneCounter == 0) return EMPTY_BONES;
        int length = boneCounter * 12;
        float[] data = reuse.length >= length ? reuse : new float[length];
        for (int i = 0; i < boneCounter; i++) {
            Matrix4f m = boneTransforms.get(i);
            int off = i * 12;
            data[off]      = m.m00(); data[off + 1]  = m.m10(); data[off + 2]  = m.m20(); data[off + 3]  = m.m30();
            data[off + 4]  = m.m01(); data[off + 5]  = m.m11(); data[off + 6]  = m.m21(); data[off + 7]  = m.m31();
            data[off + 8]  = m.m02(); data[off + 9]  = m.m12(); data[off + 10] = m.m22(); data[off + 11] = m.m32();
        }
        return data;
    }

    private static final float[] EMPTY_BONES = new float[0];
}
