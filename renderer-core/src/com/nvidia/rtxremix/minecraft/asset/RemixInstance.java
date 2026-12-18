/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixBridge;
import com.nvidia.rtxremix.Transform;

/** 渲染场景中的网格实例，引用共享网格并维护自身变换、分类和混合参数。 */
public class RemixInstance extends RemixAssetBase {

    /** Java 实例仍有效但已从场景剔除时，使用非空标记区分销毁状态。 */
    static final long INACTIVE_HANDLE = -1L;

    private RemixMesh mesh;
    private Transform transform = Transform.identity();
    private int categoryFlags;
    private InstanceInfoBlendEXT blendExt;
    /** 混合扩展的本地堆副本，首次提交时封送，实例使用期间必须保持有效。 */
    private long blendExtNative;
    private boolean doubleSided;

    /** 常驻实例的原生描述是否需要整体替换。 */
    private boolean sceneInfoDirty = true;

    public RemixInstance(RemixMesh mesh) {
        this.mesh = mesh;
    }

    /** 替换常驻实例引用的网格。 */
    public RemixInstance setMesh(RemixMesh mesh) {
        if (this.mesh == mesh) return this;
        this.mesh = mesh;
        this.sceneInfoDirty = true;
        return this;
    }

    public RemixInstance setTransform(Transform transform) {
        this.transform = transform;
        this.sceneInfoDirty = true;
        return this;
    }

    public RemixInstance setCategoryFlags(int flags) {
        if (this.categoryFlags == flags) return this;
        this.categoryFlags = flags;
        this.sceneInfoDirty = true;
        return this;
    }

    public RemixInstance setBlendExt(InstanceInfoBlendEXT ext) {
        if (this.blendExt == ext) return this;
        this.blendExt = ext;
        this.sceneInfoDirty = true;
        freeBlendExtNative();
        return this;
    }

    public RemixInstance setDoubleSided(boolean ds) {
        if (this.doubleSided == ds) return this;
        this.doubleSided = ds;
        this.sceneInfoDirty = true;
        return this;
    }

    public RemixMesh getMesh() {
        return mesh;
    }

    /** 仅供渲染线程使用的常驻场景提交路径。只有创建或修改时才向运行时发送更新。 */
    public void drawFast(RemixAPI api) {
        submitRetained(api);
    }

    /** 从场景移除实例，保留 Java 对象以供再次使用。 */
    public void hideFromScene(RemixAPI api) {
        if (handle != 0 && handle != INACTIVE_HANDLE) {
            api.sceneInstanceRemove(handle);
            replaceNativeHandle(INACTIVE_HANDLE);
        }
    }

    private void submitRetained(RemixAPI api) {
        if (mesh == null || mesh.isDeletedFast()) {
            throw new IllegalStateException("Trying to submit retained RemixInstance(hash=0x"
                    + Long.toHexString(hash) + ") with no live mesh");
        }

        if (handle == INACTIVE_HANDLE) {
            replaceNativeHandle(addSceneInstance(api));
            sceneInfoDirty = false;
        } else if (sceneInfoDirty) {
            updateSceneInstance(api, handle);
            sceneInfoDirty = false;
        }
    }

    private long addSceneInstance(RemixAPI api) {
        return api.sceneInstanceAdd(mesh.getHandleFast(), transform.matrix,
                categoryFlags, doubleSided ? 1 : 0, pNextChain());
    }

    private void updateSceneInstance(RemixAPI api, long sceneHandle) {
        api.sceneInstanceUpdate(sceneHandle, mesh.getHandleFast(), transform.matrix,
                categoryFlags, doubleSided ? 1 : 0, pNextChain());
    }

    private long pNextChain() {
        if (blendExt == null) return 0;
        if (blendExtNative == 0) blendExtNative = blendExt.allocNative(0);
        return blendExtNative;
    }

    private void freeBlendExtNative() {
        if (blendExtNative == 0) return;
        RemixBridge.freeExt(blendExtNative);
        blendExtNative = 0;
    }

    @Override
    protected long doCreate(RemixAPI api, long hash) {
        return INACTIVE_HANDLE;
    }

    @Override
    protected void doDestroy(RemixAPI api, long handle) {
        if (handle != INACTIVE_HANDLE) {
            api.sceneInstanceRemove(handle);
        }
        freeBlendExtNative();
    }

    @Override
    protected void doDisposeData() { }

    @Override
    protected String typeName() {
        return "RemixInstance";
    }
}
