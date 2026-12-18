/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;

/**
 * Remix C API 的底层 JNI 桥接类。每个方法都对应 {@code remixbridge.dll} 中的一个 {@code JNIEXPORT} 导出函数。
 * 所有句柄均为 {@code long} 表示的原始地址。通过 {@code alloc*Ext} 在 C 堆上分配扩展结构，并用 {@link #freeExt} 释放。
 *
 * <p>线程安全性与底层 {@code remixapi_Interface} 一致。虚函数表内部加锁，JNI 原生方法可重入。
 */
public final class RemixBridge {

    private RemixBridge() {}

    /**
     * @return {@link #generateWaterNormals} 所需的字节数
     */
    public static native long waterNormalsTextureSize();

    /**
     * 在调用方提供的内存中直接生成标准 RG8 水面法线动画序列帧，无需加载或初始化 Remix 运行时。
     * @param output 直接 ByteBuffer，容量至少为 {@link #waterNormalsTextureSize()} 字节
     * @param seed 可重复生成相同结果的无符号 64 位种子，默认水面使用 225
     * @param timings 可选的 double[1]，接收生成耗时，单位为秒
     * @param error 失败时接收 UTF-8 错误文本，空间足够时以 NUL 结尾
     * @return 成功时返回零，输入无效、分配失败或发生内部错误时返回非零值
     */
    public static native int generateWaterNormals(
            ByteBuffer output, long seed, double[] timings, byte[] error);

    /**
     * 通过 SetDllDirectory 和 LoadLibrary 加载 d3d9.dll，调用 remixapi_InitializeLibrary 填充虚函数表。
     * @return 成功时返回 REMIXAPI_ERROR_CODE_SUCCESS（0）
     */
    public static native int initialize(String dllPath);

    // ─── 进程命令行 ─────────────────────────────────────────────────────

    /** @return 进程环境块（PEB）中保存的当前进程命令行，崩溃转储会记录此副本 */
    public static native String processCommandLine();

    /**
     * 原地改写当前进程命令行，包括 PEB 中的副本，以及 {@code GetCommandLineW} 和 {@code GetCommandLineA} 返回的副本。
     * @param replacement 长度与 {@link #processCommandLine()} 完全一致的替换文本
     * @return 成功时为 REMIXAPI_ERROR_CODE_SUCCESS（0），无法容纳替换文本时为 REMIXAPI_ERROR_CODE_INVALID_ARGUMENTS
     */
    public static native int overwriteProcessCommandLine(String replacement);

    // ─── 进程环境 ───────────────────────────────────────────────────────

    /**
     * @return Windows 记录的当前进程工作目录。运行时相对于此目录解析路径，Windows 无法报告目录时返回 null
     */
    public static native String processWorkingDirectory();

    /**
     * 设置当前进程环境块中的变量。原生代码读取此环境块，{@code System.getenv} 则保留 JVM 启动时取得的副本。
     * @return Windows 拒绝变量名或值时返回 false
     */
    public static native boolean setProcessEnvironmentVariable(String name, String value);

    // ─── 崩溃转储 ───────────────────────────────────────────────────────

    /**
     * 设置原生崩溃时桥接层写入的小型转储是否复制栈中指针所引用的内存。该区域包含进程启动参数，因此默认关闭。
     */
    public static native void setCrashDumpDetail(boolean full);

    /**
     * 设置桥接层写入崩溃文件的目录。未设置时使用发生崩溃时的工作目录下的 {@code crash} 文件夹。
     * @param directory 父目录已存在的绝对路径
     * @return 路径过长而无法容纳文件名时返回 false
     */
    public static native boolean setCrashDirectory(String directory);

    // ─── 生命周期 ───────────────────────────────────────────────────────

    public static native int startup(long hwnd, boolean disableSrgb,
                                     boolean forceNoVkSwapchain,
                                     boolean editorMode,
                                     boolean combineGui,
                                     boolean interopImage,
                                     boolean useRemixOwnedChildWindow);

    public static native int shutdown();

    public static native int submit(int interopFlags);

    public static native int present(long hwndOverride,
                    int skipVulkanSwapchain,
                    int interopFlipY,
                    long clientDoneSemaphore_ValueToWait,
                    int disableCpuWaitForExternalSemaphores);

    /**
     * 在调用线程中受保护的 Remix 调用内部主动触发故障，用于检查原生崩溃由谁报告。
     * 故障位于 {@code d3d9.dll} 时转交运行时的崩溃报告器；设置 {@code insideJvm} 后在 {@code jvm.dll} 内触发，由 HotSpot 处理。仅供诊断使用。
     * @return 仅当运行时在触发故障前拒绝调用时返回错误码
     */
    public static native int faultInRemixCall(boolean insideJvm);

    /**
     * 设置是否优先将 Remix 调用中的致命故障交给运行时崩溃报告器。x64 下默认启用。关闭后由 HotSpot 在 {@code hs_err_pid*.log} 中
     * 报告故障和引发调用的 Java 栈帧。可在 {@link #initialize} 前调用。
     */
    public static native void setRemixFaultForwarding(boolean enabled);

    public static native int dxvkGetInteropInfo(InteropInfo outInfo);

    // ─── 材质 ───────────────────────────────────────────────────────────

    /**
     * @param pNext 在 C 堆上分配的扩展链，0 表示没有扩展。此方法返回后由调用方释放
     * @return 原生句柄，失败时返回 0
     */
    public static native long createMaterial(
            long hash,
            long albedoTexture, long normalTexture,
            long tangentTexture, long emissiveTexture,
            float emissiveIntensity,
            float emissiveR, float emissiveG, float emissiveB,
            int spriteSheetRow, int spriteSheetCol, int spriteSheetFps,
            int filterMode, int wrapModeU, int wrapModeV,
            long pNext);

    public static native int updateMaterial(
            long handle, long hash,
            long albedoTexture, long normalTexture,
            long tangentTexture, long emissiveTexture,
            float emissiveIntensity,
            float emissiveR, float emissiveG, float emissiveB,
            int spriteSheetRow, int spriteSheetCol, int spriteSheetFps,
            int filterMode, int wrapModeU, int wrapModeV,
            long pNext);

    public static native int destroyMaterial(long handle);

    // ─── 纹理 ───────────────────────────────────────────────────────────

    /**
     * @param pixelData 保存原始像素数据的直接 ByteBuffer
     * @return 原生句柄，失败时返回 0
     */
    public static native long createTextureFromMemory(
            long hash, ByteBuffer pixelData,
            int width, int height, int format, int purpose);

    /** @return 原生句柄，失败时返回 0 */
    public static native long createTextureFromFile(String filePath);

    public static native int destroyTexture(long handle);

    /**
     * 一次调用更新一个或多个现有纹理的第 0 级渐远纹理子区域。先将所有条目的补丁展平，再由原生层按 {@code entryPatchCounts} 还原分组。
     * @param handles 每个条目的原生纹理句柄
     * @param entryPatchCounts 各条目的补丁数，数组长度必须等于 {@code handles.length}
     * @param dstXs 展平后的逐补丁目标横坐标数组，长度为 entryPatchCounts 各项之和
     * @param dstYs 展平后的逐补丁目标纵坐标数组
     * @param widths 展平后的逐补丁宽度数组
     * @param heights 展平后的逐补丁高度数组
     * @param pixelBuffers 展平后的逐补丁直接 ByteBuffer 数组
     * @param rowPitches 展平后的逐补丁行跨度数组
     * @param formats 展平后的逐补丁格式数组
     */
    public static native int updateTextureFromMemory(
            long[] handles,
            int[] entryPatchCounts,
            int[] dstXs, int[] dstYs,
            int[] widths, int[] heights,
            ByteBuffer[] pixelBuffers,
            int[] rowPitches, int[] formats);

    // ─── 网格 ───────────────────────────────────────────────────────────

    /**
     * 创建具有一个或多个表面的网格。各个并行数组中下标相同的元素描述同一个表面。
     * @param vertexBuffers 包含 remixapi_HardcodedVertex 的直接 ByteBuffer 数组
     * @param vertexCounts 每个表面的顶点数
     * @param indexBuffers 包含 uint32_t 索引的直接 ByteBuffer 数组
     * @param indexCounts 每个表面的索引数
     * @param materialHandles 各表面的材质句柄
     * @param flags 表面三角形标志，参见 {@link MeshInfoSurfaceTriangles}
     * @param bonesPerVertex 每个顶点的骨骼数，0 表示该表面未使用蒙皮
     * @param blendWeightBuffers 混合权重的直接 ByteBuffer 数组，null 条目表示没有蒙皮
     * @param blendWeightCounts 权重元素数，按 float 个数计，不按字节计
     * @param blendIndexBuffers 混合索引的直接 ByteBuffer 数组，null 条目表示没有蒙皮
     * @param blendIndexCounts 索引元素数
     * @return 原生句柄，失败时返回 0
     */
    public static native long createMesh(
            long hash, int surfaceCount,
            ByteBuffer[] vertexBuffers, int[] vertexCounts,
            ByteBuffer[] indexBuffers, int[] indexCounts,
            long[] materialHandles,
            int[] flags,
            int[] bonesPerVertex,
            ByteBuffer[] blendWeightBuffers, int[] blendWeightCounts,
            ByteBuffer[] blendIndexBuffers, int[] blendIndexCounts);

    public static native int destroyMesh(long handle);

    // ─── 相机 ───────────────────────────────────────────────────────────

    /** @param pNext 由 C 分配的 CameraInfoParameterizedEXT，0 表示无扩展 */
    public static native int setupCamera(int type, float[] view16,
                                         float[] projection16, long pNext);

    /** @param materialHandle 传入 0 清除当前帧的介质 */
    public static native int setCameraMediumMaterial(long materialHandle);

    public static native int setWorldOrigin(double x, double y, double z);

    // ─── 实例 ───────────────────────────────────────────────────────────

    /** @param pNext 由 C 分配的扩展链（BlendEXT → BoneEXT → …） */
    public static native int drawInstance(long meshHandle, float[] transform12,
                                          int categoryFlags, int doubleSided,
                                          long pNext);

    /** @return 场景中保留的实例句柄，失败时返回 0 */
    public static native long sceneInstanceAdd(long meshHandle, float[] transform12,
                                               int categoryFlags, int doubleSided,
                                               long pNext);

    public static native int sceneInstanceUpdate(long sceneInstanceHandle,
                                                 long meshHandle, float[] transform12,
                                                 int categoryFlags, int doubleSided,
                                                 long pNext);

    public static native int sceneInstanceRemove(long sceneInstanceHandle);

    // ─── 灯光 ───────────────────────────────────────────────────────────

    /** @param pNext 由 C 分配的光源扩展，例如球光、平行光、矩形光或穹顶光 */
    public static native long createLight(long hash,
                                          float radianceR, float radianceG,
                                          float radianceB, long pNext);

    public static native int destroyLight(long handle);

    public static native int drawLightInstance(long handle);

    // ─── 配置 ───────────────────────────────────────────────────────────

    public static native int setConfigVariable(String key, String value);

    /**
     * 将选项最终值以 NUL 结尾的 UTF-8 文本写入 {@code outValue}，其数组长度就是容量。{@code outValue} 是普通堆数组，
     * 通过 {@code GetByteArrayElements} 复制，无需直接缓冲区。传入 null 作为 {@code outValue} 时仅查询大小。
     * @return 包含终止符的总字节数，超出容量时表示写入空间不足。其他失败返回取负的 Remix 错误码，键为 null 时对应 {@link ErrorCode#INVALID_ARGUMENTS}
     */
    public static native int getConfigVariableResolved(String key, byte[] outValue);

    /** @return 配置层句柄，失败时返回 0 */
    public static native long acquireConfigLayer(String path, float priority, float blendThreshold);

    public static native int setConfigLayerBlending(long handle, float strength, float blendThreshold);

    public static native int releaseConfigLayer(long handle);

    /** @return 已加载的运行时提供配置层 API（版本至少为 0.9.0）时返回 true */
    public static native boolean isConfigLayersSupported();

    // ─── DXVK 互操作 ────────────────────────────────────────────────────

    /** @return 以 long 表示的 IDirect3D9Ex* 指针，失败时返回 0 */
    public static native long dxvkCreateD3D9(boolean editorMode);

    public static native int dxvkRegisterD3D9Device(long device);

    /** @return 按 vkImage、semRenderDone、semResume 顺序组成的 long[3] 数组 */
    public static native long[] dxvkGetExternalSwapchain();

    public static native long dxvkGetVkImage(long surface);

    public static native int dxvkCopyRenderingOutput(long surface, int type);

    public static native int dxvkSetDefaultOutput(int type,
                                                   float r, float g,
                                                   float b, float a);

    // ─── D3D9 COM 辅助方法 ─────────────────────────────────────────────────

    /** 调用 IDirect3D9Ex::CreateDeviceEx，返回 IDirect3DDevice9Ex*。 */
    public static native long d3d9CreateDevice(long pD3D9Ex, long hwnd,
                                               int width, int height);

    /** 调用 IDirect3DDevice9::CreateRenderTarget，返回 IDirect3DSurface9*。 */
    public static native long d3d9CreateRenderTarget(long pDevice,
                                                     int width, int height,
                                                     int format);

    /** 调用 IDirect3DDevice9Ex::Reset 重置设备。 */
    public static native int d3d9Reset(long pDevice, int width, int height);

    /** 调用 IDirect3DDevice9::Present，所有矩形均传 NULL。 */
    public static native int d3d9Present(long pDevice);

    /** 对任意 COM 指针调用 IUnknown::Release。 */
    public static native int d3d9Release(long comPtr);

    // ─── 在 C 堆上分配扩展 ────────────────────────────────────────────────
    // 每个分配方法都返回以 long 表示的 C 结构指针，结构中的 pNext
    // 设置为 chainNext。不再需要时调用 freeExt() 释放。

    public static native long allocOpaqueExt(
            long roughnessTex, long metallicTex, float anisotropy,
            float albedoR, float albedoG, float albedoB,
            float opacity, float roughness, float metallic,
            boolean hasThinFilm, float thinFilmThickness,
            boolean alphaIsThinFilm,
            long heightTex, float displaceIn,
            boolean useDrawCallAlpha,
            boolean hasBlendType, int blendType, boolean invertedBlend,
            int alphaTestType, int alphaRefValue, float displaceOut,
            long chainNext);

    public static native long allocOpaqueSubsurfaceExt(
            long transmittanceTex, long thicknessTex,
            long singleScatterAlbedoTex,
            float transR, float transG, float transB,
            float measurementDist,
            float ssaR, float ssaG, float ssaB,
            float volumetricAniso, boolean diffusionProfile,
            float radiusR, float radiusG, float radiusB,
            float radiusScale, float maxSampleRadius,
            long radiusTex,
            long chainNext);

    public static native long allocTranslucentExt(
            long transmittanceTex, float refractiveIndex,
            float transR, float transG, float transB,
            float measurementDist,
            boolean hasThinWall, float thinWallThickness,
            boolean useDiffuseLayer,
            long chainNext);

    public static native long allocBlendExt(
            boolean alphaTestEnabled, int alphaTestRef, int alphaTestCompareOp,
            boolean alphaBlendEnabled,
            int srcColorBlend, int dstColorBlend, int colorBlendOp,
            int texColorArg1, int texColorArg2, int texColorOp,
            int texAlphaArg1, int texAlphaArg2, int texAlphaOp,
            int tFactor, boolean isTexFactorBlend,
            int srcAlphaBlend, int dstAlphaBlend, int alphaBlendOp,
            int writeMask, boolean isVertexColorBakedLighting,
            long chainNext);

    /**
     * @param transforms 直接 ByteBuffer，包含 count 个 float[12] 变换，每个 48 字节
     */
    public static native long allocBoneTransformsExt(ByteBuffer transforms,
                                                     int count,
                                                     long chainNext);

    /**
     * @param transforms 直接 ByteBuffer，包含 count 个 float[12] 变换，每个 48 字节
     */
    public static native long allocGpuInstancingExt(ByteBuffer transforms,
                                                    int count,
                                                    long chainNext);

    public static native long allocSphereExt(
            float px, float py, float pz, float radius,
            boolean hasShaping,
            float shapeDirX, float shapeDirY, float shapeDirZ,
            float coneAngle, float coneSoftness, float focusExponent,
            float volumetricRadianceScale,
            long chainNext);

    public static native long allocDistantExt(
            float dirX, float dirY, float dirZ,
            float angularDiameter, float volumetricRadianceScale,
            long chainNext);

    public static native long allocRectExt(
            float px, float py, float pz,
            float xAxisX, float xAxisY, float xAxisZ, float xSize,
            float yAxisX, float yAxisY, float yAxisZ, float ySize,
            float dirX, float dirY, float dirZ,
            boolean hasShaping,
            float shapeDirX, float shapeDirY, float shapeDirZ,
            float coneAngle, float coneSoftness, float focusExponent,
            float volumetricRadianceScale,
            long chainNext);

    public static native long allocDiskExt(
            float px, float py, float pz,
            float xAxisX, float xAxisY, float xAxisZ, float xRadius,
            float yAxisX, float yAxisY, float yAxisZ, float yRadius,
            float dirX, float dirY, float dirZ,
            boolean hasShaping,
            float shapeDirX, float shapeDirY, float shapeDirZ,
            float coneAngle, float coneSoftness, float focusExponent,
            float volumetricRadianceScale,
            long chainNext);

    public static native long allocCylinderExt(
            float px, float py, float pz,
            float radius,
            float axisX, float axisY, float axisZ,
            float axisLength,
            float volumetricRadianceScale,
            long chainNext);

    public static native long allocDomeExt(float[] transform12,
                                           long colorTexture,
                                           float opacity,
                                           int blendType,
                                           long chainNext);

    public static native long allocCameraParamExt(
            float posX, float posY, float posZ,
            float fwdX, float fwdY, float fwdZ,
            float upX, float upY, float upZ,
            float rightX, float rightY, float rightZ,
            float fovY, float aspect, float nearPlane, float farPlane,
            long chainNext);

    /** 仅释放批量绘制的实例化节点和变换数组，保留节点后借用的扩展链。 */
    static native void freeGpuInstancingHead(long extPtr);

    /** 释放以该指针为首的整个扩展链。传入零时不执行操作。 */
    public static native void freeExt(long extPtr);

    // ─── Tracy 性能分析 ─────────────────────────────────────────────────

    /** 开始一个 Tracy 计时区域，返回供 {@link #tracyZoneEnd} 使用的不透明上下文。 */
    public static native long tracyZoneBegin(String name);

    /** 结束由 {@link #tracyZoneBegin} 开始的 Tracy 计时区域。 */
    public static native void tracyZoneEnd(long ctx);

    /** 设置调用线程在 Tracy 中的显示名称。 */
    public static native void tracySetThreadName(String name);

    /** 向 Tracy 绘图轨道发送带名称的数值样本。 */
    public static native void tracyPlot(String name, double value);

    /** 向 Tracy 时间线发送消息。 */
    public static native void tracyMessage(String message);

    /** 向 Tracy 发送带名称的帧标记。 */
    public static native void tracyFrameMark(String name);


    /** 封装 LWJGL 未公开的 glSemaphoreParameterui64vEXT。 */
    public static native int openglSemaphoreParameterui64vEXT(int semaphore, int pname, long param0);
    /** 封装 LWJGL 未报告的其他 NV_timeline_semaphore 函数。 */
    public static native int openglSemaphoreParameterivNV(int semaphore, int pname, int param0);
    public static native int openglCreateSemaphoresNV();

    public static int GL_SEMAPHORE_TYPE_NV = 0x95B3;
    public static int GL_SEMAPHORE_TYPE_BINARY_NV = 0x95B4;
    public static int GL_SEMAPHORE_TYPE_TIMELINE_NV = 0x95B5;
    public static int GL_TIMELINE_SEMAPHORE_VALUE_NV = 0x9595;
}
