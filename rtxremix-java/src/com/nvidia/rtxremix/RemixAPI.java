/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;

/**
 * RTX Remix API 的主入口，以简洁的接口封装 {@link RemixBridge} 的静态原生方法。
 *
 * <p>使用示例</p>
 * <pre>
 * RemixAPI remix = RemixAPI.load("d3d9.dll");
 * remix.startup(hwnd);
 *
 * // 创建网格和灯光，设置相机，绘制实例……
 * remix.present();
 *
 * remix.shutdown();
 * </pre>
 */
public class RemixAPI {
    /**
     * 除较长的哈希列表外，其他值都能直接容纳。因此通过 {@link #getConfigVariableResolved(String)} 读取时通常只需调用一次。
     */
    private static final int CONFIG_VALUE_INITIAL_CAPACITY = 256;

    private boolean initialized = false;
    private static final float[] IDENTITY_TRANSFORM = {
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f
    };

    // JNI 桥接库绑定完成，即 System.load 或 loadLibrary 正常返回后，置为真。
    // 此标记与 initialize() 是否成功无关。Tracy 区域计时调用只依赖已绑定的 JNI 符号，
    // 无需完整初始化 d3d9 运行时。
    // 只要此标记为真，即可安全调用。
    private static volatile boolean nativeLoaded = false;

    public static final int COPY_OUTPUT_FINAL_COLOR     = 0;
    public static final int COPY_OUTPUT_DEPTH           = 1;
    public static final int COPY_OUTPUT_NORMALS         = 2;
    public static final int COPY_OUTPUT_OBJECT_PICKING  = 3;
    public static final int COPY_OUTPUT_GUI             = 4;

    private RemixAPI() {}

    public static long makeVersion(int major, int minor, int patch) {
        return ((long) major << 48) | ((long) minor << 16) | (long) patch;
    }

    /**
     * 加载 Remix 动态库并通过 JNI 初始化 API。
     * @param dllPath RTX Remix 的 d3d9.dll 文件路径
     * @return 可直接使用的 RemixAPI 实例
     * @throws RemixException 动态库无法加载或初始化时抛出
     */
    public static RemixAPI load(String dllPath) {
        java.io.File dllFile = bindBridge(dllPath);
        int result = RemixBridge.initialize(dllFile.getAbsolutePath());
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("Failed to initialize Remix library", result);
        }

        RemixAPI api = new RemixAPI();
        api.initialized = true;
        return api;
    }

    /**
     * 清除当前进程命令行中 {@code options} 指定的选项值，避免运行时崩溃转储记录它们。
     * 无论值位于下一参数还是 {@code =} 之后，都替换成等长的星号。保留命令行长度和参数边界，不影响进程已解析的值。
     *
     * <p>在 {@link #load(String)} 前调用，使运行时始终只看到处理后的命令行。此操作仅清除命令行本身的副本，进程已复制的内容
     * （例如解析后的参数）仍留在内存中，仍可能出现在转储里。
     * @param dllPath RTX Remix 的 d3d9.dll 路径，仅绑定同目录的 JNI 桥接库，不加载运行时
     * @param options 与完整参数匹配的选项名，例如 {@code --password}
     * @return 实际清除的值数量
     * @throws RemixException 找不到动态库或无法改写命令行时抛出
     */
    public static int redactCommandLineOptions(String dllPath, Collection<String> options) {
        bindBridge(dllPath);
        CommandLineRedaction.Result redaction =
                CommandLineRedaction.redact(RemixBridge.processCommandLine(), options);
        if (redaction.blankedValues() > 0) {
            int result = RemixBridge.overwriteProcessCommandLine(redaction.commandLine());
            if (result != ErrorCode.SUCCESS) {
                throw new RemixException("Failed to rewrite the process command line", result);
            }
        }
        return redaction.blankedValues();
    }

    /**
     * 返回运行时解析相对路径所用的工作目录。JVM 的 {@code user.dir} 仅反映启动时的目录，且可能被启动器覆盖。
     * @param dllPath RTX Remix 的 d3d9.dll 路径，仅绑定同目录的 JNI 桥接库，不加载运行时
     * @return 进程工作目录
     * @throws RemixException 找不到动态库或 Windows 无法返回目录时抛出
     */
    public static String processWorkingDirectory(String dllPath) {
        bindBridge(dllPath);
        String directory = RemixBridge.processWorkingDirectory();
        if (directory == null) {
            throw new RemixException("Failed to read the process working directory",
                    ErrorCode.GENERAL_FAILURE);
        }
        return directory;
    }

    /**
     * 设置当前进程的环境变量，运行时通过这些变量读取文件位置。部分变量在加载时读取，须在 {@link #load(String)} 前调用。
     * @param dllPath RTX Remix 的 d3d9.dll 路径，仅绑定同目录的 JNI 桥接库，不加载运行时
     * @param variables 变量名及其对应值
     * @throws RemixException 找不到动态库或变量设置失败时抛出
     */
    public static void setProcessEnvironment(String dllPath, Map<String, String> variables) {
        bindBridge(dllPath);
        for (Map.Entry<String, String> variable : variables.entrySet()) {
            if (!RemixBridge.setProcessEnvironmentVariable(variable.getKey(), variable.getValue())) {
                throw new RemixException(
                        "Failed to set the environment variable " + variable.getKey(),
                        ErrorCode.GENERAL_FAILURE);
            }
        }
    }

    /**
     * 设置原生崩溃后桥接层写入文件的目录。在 {@link #load(String)} 前调用，以便运行时启动期间发生的崩溃也写入同一位置。
     * @param dllPath RTX Remix 的 d3d9.dll 路径，仅绑定同目录的 JNI 桥接库，不加载运行时
     * @param directory 父目录已存在的绝对路径
     * @return 路径过长，无法容纳文件名时返回 false，桥接层仍用工作目录下的 {@code crash} 文件夹
     * @throws RemixException 找不到动态库时抛出
     */
    public static boolean setCrashDirectory(String dllPath, String directory) {
        bindBridge(dllPath);
        return RemixBridge.setCrashDirectory(directory);
    }

    private static java.io.File bindBridge(String dllPath) {
        java.io.File dllFile = new java.io.File(dllPath);
        if (!dllFile.exists()) {
            throw new RemixException("Remix DLL not found: " + dllPath,
                    ErrorCode.LOAD_LIBRARY_FAILURE);
        }

        // 从 d3d9.dll 所在目录加载 JNI 桥接库。
        String parentDir = dllFile.getParent();
        if (parentDir != null) {
            String bridgePath = parentDir + java.io.File.separator + "remixbridge.dll";
            java.io.File bridgeFile = new java.io.File(bridgePath);
            if (bridgeFile.exists()) {
                System.load(bridgeFile.getAbsolutePath());
            } else {
                // 尝试从 java.library.path 加载。
                System.loadLibrary("remixbridge");
            }
        } else {
            System.loadLibrary("remixbridge");
        }
        // 桥接层 JNI 符号已完成绑定，记录其状态。
        // 这样即使调用方捕获了后续 initialize() 抛出的 RemixException，
        // 并在 RemixAPI 尚未完整初始化时继续运行，静态探针
        // （tracyBegin、tracyEnd 和 tracyThreadName）仍可安全地按绑定状态决定是否调用。
        nativeLoaded = true;
        return dllFile;
    }

    // ─── 崩溃转储 ───────────────────────────────────────────────────────

    /**
     * 设置原生崩溃时，桥接层写入的小型转储是否包含栈中指针指向的内存。启用后可以还原出错线程使用的对象，
     * 但也会包含启动参数及启动器传入的访问令牌，因此只能在转储不会外泄时启用。默认关闭。
     * @param full 为真时复制栈中指针指向的内存
     */
    public void setCrashDumpDetail(boolean full) {
        RemixBridge.setCrashDumpDetail(full);
    }

    // ─── 生命周期 ───────────────────────────────────────────────────────

    public void startup(StartupInfo info) {
        checkInitialized();
        int result = RemixBridge.startup(
            info.hwnd,
                info.disableSrgbConversionForOutput,
                info.forceNoVkSwapchain,
                info.editorModeEnabled,
            info.combineGuiInFinalColor,
            info.interopImage,
            info.useRemixOwnedChildWindow
        );
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("Startup failed", result);
        }
    }

    public void shutdown() {
        if (!initialized) return;
        markNativeRuntimeUnavailable();
        try {
            RemixBridge.shutdown();
        } finally {
            initialized = false;
        }
    }

    public void submit(SubmitInfo info) {
        checkInitialized();
        int result = RemixBridge.submit(info != null ? info.interopFlags : 0);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("Submit failed", result);
    }
    }

    public void present(PresentInfo info) {
        checkInitialized();
        int result = RemixBridge.present(
            info != null ? info.hwndOverride : 0,
            info != null ? info.skipVulkanSwapchain : 0,
            info != null ? info.interopFlipY : 0,
            info != null ? info.clientDoneSemaphore_ValueToWait : 0L,
            info != null ? info.disableCpuWaitForExternalSemaphores : 0);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("Present failed", result);
        }
    }

    /**
     * 在当前线程的 Remix 调用内部触发进程崩溃以验证崩溃报告，参见 {@link RemixBridge#faultInRemixCall}。
     * 仅供诊断使用。除非运行时拒绝调用，否则此方法不会返回。
     * @throws RemixException 运行时拒绝调用且未发生故障时抛出
     */
    public void faultInRemixCall(boolean insideJvm) {
        checkInitialized();
        int result = RemixBridge.faultInRemixCall(insideJvm);
        throw new RemixException("Remix call did not fault", result);
    }

    /**
     * 设置是否将 Remix 调用中的致命故障转交运行时的崩溃报告器，参见 {@link RemixBridge#setRemixFaultForwarding}。
     */
    public void setFaultForwarding(boolean enabled) {
        RemixBridge.setRemixFaultForwarding(enabled);
    }

    // ─── 材质 ───────────────────────────────────────────────────────────

    public long createMaterial(MaterialInfo info) {
        checkInitialized();
        long pNext = allocMaterialPNext(info);
        try {
            long handle = RemixBridge.createMaterial(
                    info.hash,
                    info.albedoTexture, info.normalTexture,
                    info.tangentTexture, info.emissiveTexture,
                    info.emissiveIntensity,
                    info.emissiveColorConstant.x,
                    info.emissiveColorConstant.y,
                    info.emissiveColorConstant.z,
                    info.spriteSheetRow, info.spriteSheetCol, info.spriteSheetFps,
                    info.filterMode, info.wrapModeU, info.wrapModeV,
                    pNext);
            if (handle == 0) {
                throw new RemixException("CreateMaterial failed", ErrorCode.GENERAL_FAILURE);
            }
            return handle;
        } finally {
            if (pNext != 0) RemixBridge.freeExt(pNext);
        }
    }

    public void updateMaterial(long handle, MaterialInfo info) {
        checkInitialized();
        long pNext = allocMaterialPNext(info);
        try {
            int result = RemixBridge.updateMaterial(
                    handle, info.hash,
                    info.albedoTexture, info.normalTexture,
                    info.tangentTexture, info.emissiveTexture,
                    info.emissiveIntensity,
                    info.emissiveColorConstant.x,
                    info.emissiveColorConstant.y,
                    info.emissiveColorConstant.z,
                    info.spriteSheetRow, info.spriteSheetCol, info.spriteSheetFps,
                    info.filterMode, info.wrapModeU, info.wrapModeV,
                    pNext);
            if (result != ErrorCode.SUCCESS) {
                throw new RemixException("UpdateMaterial failed", result);
            }
        } finally {
            if (pNext != 0) RemixBridge.freeExt(pNext);
        }
    }

    private long allocMaterialPNext(MaterialInfo info) {
        if (info.opaqueExt != null) {
            MaterialInfoOpaqueEXT o = info.opaqueExt;
            long subsurfacePtr = 0;
            if (o.subsurfaceExt != null) {
                MaterialInfoOpaqueSubsurfaceEXT s = o.subsurfaceExt;
                subsurfacePtr = RemixBridge.allocOpaqueSubsurfaceExt(
                        s.subsurfaceTransmittanceTexture,
                        s.subsurfaceThicknessTexture,
                        s.subsurfaceSingleScatteringAlbedoTexture,
                        s.subsurfaceTransmittanceColor.x,
                        s.subsurfaceTransmittanceColor.y,
                        s.subsurfaceTransmittanceColor.z,
                        s.subsurfaceMeasurementDistance,
                        s.subsurfaceSingleScatteringAlbedo.x,
                        s.subsurfaceSingleScatteringAlbedo.y,
                        s.subsurfaceSingleScatteringAlbedo.z,
                        s.subsurfaceVolumetricAnisotropy,
                        s.subsurfaceDiffusionProfile != 0,
                        s.subsurfaceRadius.x, s.subsurfaceRadius.y, s.subsurfaceRadius.z,
                        s.subsurfaceRadiusScale, s.subsurfaceMaxSampleRadius,
                        s.subsurfaceRadiusTexture, 0);
            }
            return RemixBridge.allocOpaqueExt(
                    o.roughnessTexture, o.metallicTexture, o.anisotropy,
                    o.albedoConstant.x, o.albedoConstant.y, o.albedoConstant.z,
                    o.opacityConstant, o.roughnessConstant, o.metallicConstant,
                    o.thinFilmThickness_hasvalue != 0, o.thinFilmThickness_value,
                    o.alphaIsThinFilmThickness != 0,
                    o.heightTexture, o.displaceIn,
                    o.useDrawCallAlphaState != 0,
                    o.blendType_hasvalue != 0, o.blendType_value, o.invertedBlend != 0,
                    o.alphaTestType, o.alphaReferenceValue, o.displaceOut,
                    subsurfacePtr);
        } else if (info.translucentExt != null) {
            MaterialInfoTranslucentEXT t = info.translucentExt;
            return RemixBridge.allocTranslucentExt(
                    t.transmittanceTexture, t.refractiveIndex,
                    t.transmittanceColor.x, t.transmittanceColor.y,
                    t.transmittanceColor.z,
                    t.transmittanceMeasurementDistance,
                    t.thinWallThickness_hasvalue != 0, t.thinWallThickness_value,
                    t.useDiffuseLayer != 0, 0);
        }
        return 0;
    }

    public void destroyMaterial(long handle) {
        checkInitialized();
        int result = RemixBridge.destroyMaterial(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DestroyMaterial failed", result);
        }
    }

    // ─── 纹理 ───────────────────────────────────────────────────────────

    public int waterNormalsTextureSize() {
        long size = RemixBridge.waterNormalsTextureSize();
        if (size <= 0 || size > Integer.MAX_VALUE) {
            throw new IllegalStateException("Invalid water-normal texture size: " + size);
        }
        return (int) size;
    }

    /**
     * 将标准 RG8 水面法线序列帧写入直接缓冲区，使用 {@link TexturePurpose#NORMAL_OTH} 的半球八面体编码。
     * @return 原生生成过程的耗时，单位为秒
     */
    public double generateWaterNormals(ByteBuffer output, long seed) {
        if (output == null || !output.isDirect()) {
            throw new IllegalArgumentException("Water-normal output must be a direct ByteBuffer");
        }
        int size = waterNormalsTextureSize();
        if (output.capacity() < size) {
            throw new IllegalArgumentException(
                    "Water-normal output capacity " + output.capacity() + " is less than " + size);
        }
        double[] timings = new double[1];
        byte[] error = new byte[512];
        int result = RemixBridge.generateWaterNormals(output, seed, timings, error);
        if (result != 0) {
            int length = 0;
            while (length < error.length && error[length] != 0) {
                length++;
            }
            String detail = new String(error, 0, length, StandardCharsets.UTF_8);
            throw new RemixException(
                    detail.isEmpty() ? "Water-normal generation failed" : detail,
                    ErrorCode.GENERAL_FAILURE);
        }
        output.position(0);
        output.limit(size);
        return timings[0];
    }

    public long createTextureFromMemory(TextureFromMemoryInfo info) {
        checkInitialized();
        long handle = RemixBridge.createTextureFromMemory(
                info.hash, info.pixelData,
                info.width, info.height, info.format, info.purpose);
        if (handle == 0) {
            throw new RemixException("CreateTextureFromMemory failed",
                    ErrorCode.GENERAL_FAILURE);
        }
        return handle;
    }

    public long createTextureFromFile(String filePath) {
        checkInitialized();
        long handle = RemixBridge.createTextureFromFile(filePath);
        if (handle == 0) {
            throw new RemixException("CreateTextureFromFile failed for: " + filePath,
                    ErrorCode.GENERAL_FAILURE);
        }
        return handle;
    }

    public void destroyTexture(long handle) {
        checkInitialized();
        int result = RemixBridge.destroyTexture(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DestroyTexture failed", result);
        }
    }

    public void updateTextureFromMemory(TexturePatchInfo info) {
        checkInitialized();
        if (info == null || info.entries == null || info.entries.length == 0) {
            return;
        }

        // 第一遍先统计所有条目中的补丁总数，
        // 以便只分配一次按补丁展平的数组。
        int entryCount = info.entries.length;
        int totalPatches = 0;
        for (int e = 0; e < entryCount; e++) {
            TextureBatchEntry entry = info.entries[e];
            if (entry == null || entry.patches == null || entry.patches.length == 0) {
                throw new RemixException("UpdateTextureFromMemory entry is missing patches",
                        ErrorCode.INVALID_ARGUMENTS);
            }
            totalPatches += entry.patches.length;
        }
        if (totalPatches == 0) {
            return;
        }

        long[] handles = new long[entryCount];
        int[] entryPatchCounts = new int[entryCount];
        int[] dstXs = new int[totalPatches];
        int[] dstYs = new int[totalPatches];
        int[] widths = new int[totalPatches];
        int[] heights = new int[totalPatches];
        ByteBuffer[] pixelBuffers = new ByteBuffer[totalPatches];
        int[] rowPitches = new int[totalPatches];
        int[] formats = new int[totalPatches];

        int flat = 0;
        for (int e = 0; e < entryCount; e++) {
            TextureBatchEntry entry = info.entries[e];
            handles[e] = entry.handle;
            entryPatchCounts[e] = entry.patches.length;
            for (int p = 0; p < entry.patches.length; p++) {
                TexturePatch patch = entry.patches[p];
                if (patch == null || patch.pixelData == null) {
                    throw new RemixException("UpdateTextureFromMemory patch is missing pixel data",
                            ErrorCode.INVALID_ARGUMENTS);
                }
                dstXs[flat] = patch.dstX;
                dstYs[flat] = patch.dstY;
                widths[flat] = patch.width;
                heights[flat] = patch.height;
                pixelBuffers[flat] = patch.pixelData;
                rowPitches[flat] = patch.rowPitch;
                formats[flat] = patch.format;
                flat++;
            }
        }

        int result = RemixBridge.updateTextureFromMemory(
                handles, entryPatchCounts,
                dstXs, dstYs,
                widths, heights,
                pixelBuffers,
                rowPitches, formats);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("UpdateTextureFromMemory failed", result);
        }
    }

    // ─── 网格 ───────────────────────────────────────────────────────────

    public long createMesh(MeshInfo info) {
        checkInitialized();
        int n = info.surfaces != null ? info.surfaces.length : 0;
        if (n == 0) {
            throw new RemixException("CreateMesh: no surfaces", ErrorCode.INVALID_ARGUMENTS);
        }
        ByteBuffer[] vbs = new ByteBuffer[n];
        int[] vcs = new int[n];
        ByteBuffer[] ibs = new ByteBuffer[n];
        int[] ics = new int[n];
        long[] mats = new long[n];
        int[] flags = new int[n];
        int[] bpv = new int[n];
        ByteBuffer[] bwbs = new ByteBuffer[n];
        int[] bwcs = new int[n];
        ByteBuffer[] bibs = new ByteBuffer[n];
        int[] bics = new int[n];

        for (int i = 0; i < n; i++) {
            MeshInfoSurfaceTriangles s = info.surfaces[i];
            vbs[i] = s.vertexBuffer;
            vcs[i] = s.vertexCount;
            ibs[i] = s.indexBuffer;
            ics[i] = s.indexCount;
            mats[i] = s.material;
            flags[i] = s.flags;
            bpv[i] = s.skinning_hasvalue ? s.skinning_bonesPerVertex : 0;
            bwbs[i] = s.skinning_blendWeights;
            bwcs[i] = s.skinning_blendWeightsCount;
            bibs[i] = s.skinning_blendIndices;
            bics[i] = s.skinning_blendIndicesCount;
        }

        long handle = RemixBridge.createMesh(info.hash, n,
                vbs, vcs, ibs, ics, mats, flags,
                bpv, bwbs, bwcs, bibs, bics);
        if (handle == 0) {
            throw new RemixException("CreateMesh failed", ErrorCode.GENERAL_FAILURE);
        }
        return handle;
    }

    public void destroyMesh(long handle) {
        checkInitialized();
        int result = RemixBridge.destroyMesh(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DestroyMesh failed", result);
        }
    }

    // ─── 相机 ───────────────────────────────────────────────────────────

    public void setupCamera(CameraInfo info) {
        checkInitialized();
        long pNext = 0;
        if (info.parameterizedExt != null) {
            CameraInfoParameterizedEXT p = info.parameterizedExt;
            pNext = RemixBridge.allocCameraParamExt(
                    p.position.x, p.position.y, p.position.z,
                    p.forward.x, p.forward.y, p.forward.z,
                    p.up.x, p.up.y, p.up.z,
                    p.right.x, p.right.y, p.right.z,
                    p.fovYInDegrees, p.aspect, p.nearPlane, p.farPlane, 0);
        }
        try {
            int result = RemixBridge.setupCamera(info.type, info.view, info.projection, pNext);
            if (result != ErrorCode.SUCCESS) {
                throw new RemixException("SetupCamera failed", result);
            }
        } finally {
            if (pNext != 0) RemixBridge.freeExt(pNext);
        }
    }

    public void setCameraMediumMaterial(long materialHandle) {
        checkInitialized();
        int result = RemixBridge.setCameraMediumMaterial(materialHandle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SetCameraMediumMaterial failed", result);
        }
    }

    /**
     * 设置后续调用中位置所参照的世界原点。运行时按原点差值移动先前提交的所有内容，保持世界位置不变，无需重新提交。
     * @throws RemixException 运行时场景配置无法移动保留状态时，携带 {@link ErrorCode#NOT_SUPPORTED} 抛出
     */
    public void setWorldOrigin(double x, double y, double z) {
        checkInitialized();
        int result = RemixBridge.setWorldOrigin(x, y, z);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SetWorldOrigin failed", result);
        }
    }

    // ─── 实例 ───────────────────────────────────────────────────────────

    /**
     * 使用预先准备的参数绘制网格实例。
     * @param meshHandle createMesh 返回的句柄
     * @param transform 用 float[12] 表示的 3×4 矩阵
     * @param categoryFlags 实例类别标志位
     * @param doubleSided 1 表示双面绘制
     * @param pNext 预分配的混合或骨骼扩展链，无扩展时为 0
     */
    public void drawInstance(long meshHandle, float[] transform,
                             int categoryFlags, int doubleSided, long pNext) {
        checkInitialized();
        int result = RemixBridge.drawInstance(meshHandle, transform,
                categoryFlags, doubleSided, pNext);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DrawInstance failed", result);
        }
    }

    /** 添加持续保留在场景中的实例，直至显式移除。 */
    public long sceneInstanceAdd(long meshHandle, float[] transform,
                                 int categoryFlags, int doubleSided, long pNext) {
        checkInitialized();
        long handle = RemixBridge.sceneInstanceAdd(meshHandle, transform,
                categoryFlags, doubleSided, pNext);
        if (handle == 0) {
            throw new RemixException("SceneInstanceAdd failed", ErrorCode.GENERAL_FAILURE);
        }
        return handle;
    }

    /** 完整替换保留实例的描述。 */
    public void sceneInstanceUpdate(long sceneInstanceHandle,
                                    long meshHandle, float[] transform,
                                    int categoryFlags, int doubleSided, long pNext) {
        checkInitialized();
        int result = RemixBridge.sceneInstanceUpdate(sceneInstanceHandle,
                meshHandle, transform, categoryFlags, doubleSided, pNext);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SceneInstanceUpdate failed", result);
        }
    }

    /** 从场景中移除保留实例。 */
    public void sceneInstanceRemove(long sceneInstanceHandle) {
        checkInitialized();
        int result = RemixBridge.sceneInstanceRemove(sceneInstanceHandle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SceneInstanceRemove failed", result);
        }
    }

    /**
     * 为这次绘制分配临时扩展链。释放链头会递归释放各节点及其变换数组，
     * 即使绘制中途失败，也不能再次释放链中的其他节点。
     */
    public void drawInstance(InstanceInfo info) {
        long head = 0;
        try {
            if (info.boneTransformsExt != null && info.boneTransformsExt.transformData != null) {
                head = RemixBridge.allocBoneTransformsExt(
                        info.boneTransformsExt.transformData, info.boneTransformsExt.count, head);
            }
            if (info.gpuInstancingExt != null && info.gpuInstancingExt.transformData != null
                    && info.gpuInstancingExt.count > 0) {
                head = RemixBridge.allocGpuInstancingExt(
                        info.gpuInstancingExt.transformData, info.gpuInstancingExt.count, head);
            }
            if (info.blendExt != null) {
                head = info.blendExt.allocateCopy(head);
            }
            drawInstance(info.mesh, info.transform.matrix, info.categoryFlags, info.doubleSided, head);
        } finally {
            if (head != 0) RemixBridge.freeExt(head);
        }
    }

    /**
     * 批量绘制相同网格的实例。
     * @param transforms 直接缓冲区，每个变换由 12 个浮点数组成
     * @param pNext 借用的扩展链，所有权仍属于调用方
     */
    public void drawInstanced(long meshHandle, ByteBuffer transforms,
                              int instanceCount, int categoryFlags,
                              int doubleSided, long pNext) {
        if (instanceCount <= 0) return;
        checkInitialized();

        long gpuPNext = RemixBridge.allocGpuInstancingExt(transforms, instanceCount, pNext);
        try {
            drawInstance(meshHandle, IDENTITY_TRANSFORM, categoryFlags, doubleSided, gpuPNext);
        } finally {
            RemixBridge.freeGpuInstancingHead(gpuPNext);
        }
    }

    // ─── 灯光 ───────────────────────────────────────────────────────────

    public long createLight(LightInfo info) {
        checkInitialized();
        long pNext = allocLightPNext(info);
        try {
            long handle = RemixBridge.createLight(info.hash,
                    info.radiance.x, info.radiance.y, info.radiance.z, pNext);
            if (handle == 0) {
                throw new RemixException("CreateLight failed", ErrorCode.GENERAL_FAILURE);
            }
            return handle;
        } finally {
            if (pNext != 0) RemixBridge.freeExt(pNext);
        }
    }

    private long allocLightPNext(LightInfo info) {
        if (info.sphereExt != null) {
            LightInfoSphereEXT s = info.sphereExt;
            return RemixBridge.allocSphereExt(
                    s.position.x, s.position.y, s.position.z, s.radius,
                    s.shaping_hasvalue,
                    s.shaping_direction.x, s.shaping_direction.y, s.shaping_direction.z,
                    s.shaping_coneAngleDegrees, s.shaping_coneSoftness, s.shaping_focusExponent,
                    s.volumetricRadianceScale, 0);
        } else if (info.distantExt != null) {
            LightInfoDistantEXT d = info.distantExt;
            return RemixBridge.allocDistantExt(
                    d.direction.x, d.direction.y, d.direction.z,
                    d.angularDiameterDegrees, d.volumetricRadianceScale, 0);
        } else if (info.rectExt != null) {
            LightInfoRectEXT r = info.rectExt;
            return RemixBridge.allocRectExt(
                    r.position.x, r.position.y, r.position.z,
                    r.xAxis.x, r.xAxis.y, r.xAxis.z, r.xSize,
                    r.yAxis.x, r.yAxis.y, r.yAxis.z, r.ySize,
                    r.direction.x, r.direction.y, r.direction.z,
                    r.shaping_hasvalue,
                    r.shaping_direction.x, r.shaping_direction.y, r.shaping_direction.z,
                    r.shaping_coneAngleDegrees, r.shaping_coneSoftness,
                    r.shaping_focusExponent,
                    r.volumetricRadianceScale, 0);
        } else if (info.diskExt != null) {
            LightInfoDiskEXT d = info.diskExt;
            return RemixBridge.allocDiskExt(
                    d.position.x, d.position.y, d.position.z,
                    d.xAxis.x, d.xAxis.y, d.xAxis.z, d.xRadius,
                    d.yAxis.x, d.yAxis.y, d.yAxis.z, d.yRadius,
                    d.direction.x, d.direction.y, d.direction.z,
                    d.shaping_hasvalue,
                    d.shaping_direction.x, d.shaping_direction.y, d.shaping_direction.z,
                    d.shaping_coneAngleDegrees, d.shaping_coneSoftness,
                    d.shaping_focusExponent,
                    d.volumetricRadianceScale, 0);
        } else if (info.cylinderExt != null) {
            LightInfoCylinderEXT c = info.cylinderExt;
            return RemixBridge.allocCylinderExt(
                    c.position.x, c.position.y, c.position.z,
                    c.radius,
                    c.axis.x, c.axis.y, c.axis.z,
                    c.axisLength,
                    c.volumetricRadianceScale, 0);
        } else if (info.domeExt != null) {
            LightInfoDomeEXT d = info.domeExt;
            return RemixBridge.allocDomeExt(
                    d.transform, d.colorTexture, d.opacity, d.blendType, 0);
        }
        return 0;
    }

    public void destroyLight(long handle) {
        checkInitialized();
        int result = RemixBridge.destroyLight(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DestroyLight failed", result);
        }
    }

    public void drawLightInstance(long handle) {
        checkInitialized();
        int result = RemixBridge.drawLightInstance(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("DrawLightInstance failed", result);
        }
    }

    // ─── 配置 ───────────────────────────────────────────────────────────

    public void setConfigVariable(String key, String value) {
        checkInitialized();
        int result = RemixBridge.setConfigVariable(key, value);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SetConfigVariable failed", result);
        }
    }

    /**
     * 读取配置层合并后渲染器实际使用的值，以 {@code .conf} 文件和 {@link #setConfigVariable} 采用的文本格式返回。
     * 布尔值为 {@code True} 或 {@code False}，枚举为整数，向量用逗号分隔各分量，浮点数只保留 6 位有效数字，
     * 因此把高精度浮点数或向量读出再写回会发生舍入。
     *
     * <p>包括 {@link #setConfigVariable} 和配置层在内的大多数改动会在每帧结束时由运行时渲染线程更新选项后生效。
     * 少数运行时内部操作会立即生效，例如从运行时菜单开始场景捕获。渲染线程可能落后于应用数帧，
     * 所以读到的是渲染线程当前的值，未必与应用当前帧同步。
     *
     * <p>在 {@link #setConfigVariable} 之后立即读取，可能得到旧值，也可能恰好跨过两次调用之间的更新而得到新值，
     * 因此不能用读取结果判断帧边界。若需在当前值基础上继续修改，请自行记录写入值。
     * 多次读取不同的键也无法得到一致快照，因为两次读取之间可能发生选项更新。
     * @throws RemixException 键不属于任何选项或命名空间、动态选项命名空间中的键格式有误，
     *         或在 {@link #startup} 加载配置前读取时抛出
     */
    public String getConfigVariableResolved(String key) {
        byte[] value = new byte[CONFIG_VALUE_INITIAL_CAPACITY];
        int size = getConfigVariableResolved(key, value);
        while (size > value.length) {
            value = new byte[size];
            size = getConfigVariableResolved(key, value);
        }
        return new String(value, 0, size - 1, StandardCharsets.UTF_8);
    }

    /**
     * 按 {@link #getConfigVariableResolved(String)} 的规则读取最终值，写入调用方提供的缓冲区。每帧读取时可复用缓冲区，避免分配内存。
     * @param buffer 接收 UTF-8 编码的值和末尾的 NUL 字节
     * @return 所需字节数，包含 NUL 字节。若大于 {@code buffer.length} 则表示空间不足，缓冲区中没有该值
     * @throws RemixException 条件与 {@link #getConfigVariableResolved(String)} 相同
     */
    public int getConfigVariableResolved(String key, byte[] buffer) {
        checkInitialized();
        int size = RemixBridge.getConfigVariableResolved(key, buffer);
        if (size < 0) {
            throw new RemixException("GetConfigVariableResolved failed for " + key, -size);
        }
        return size;
    }

    /**
     * 获取配置文件对应的选项层，注册到运行时并逐帧计算混合结果。没有匹配的缓存时会同步解析文件，只有文件缺失或无法读取才会失败。
     * 没有选项的文件（例如只有注释的占位文件）也可成功获取，生成的层不产生效果。建议使用绝对路径，相对路径基于进程工作目录解析。
     * 新建层默认关闭，混合强度为 0，可通过 {@link #setConfigLayerBlending(long, float, float)} 启用并提高强度。
     * 以相同优先级和路径重复获取会复用同一句柄，无需再次解析，每次获取都必须对应一次 {@link #releaseConfigLayer(long)} 调用。
     * @param path .conf 文件路径，建议使用绝对路径
     * @param priority 必须为有限数值。逐项采用优先级较高的层，优先级相同时采用路径字典序较早的层
     * @param blendThreshold 非浮点选项的切换阈值，必须为有限数值，将限制在 [0,1] 内
     * @return 不透明的配置层句柄
     * @throws RemixException 无法获取配置层时抛出
     */
    public long acquireConfigLayer(String path, float priority, float blendThreshold) {
        checkInitialized();
        long handle = RemixBridge.acquireConfigLayer(path, priority, blendThreshold);
        if (handle == 0) {
            throw new RemixException("AcquireConfigLayer failed", ErrorCode.GENERAL_FAILURE);
        }
        return handle;
    }

    /**
     * 设置配置层的混合强度和阈值。二者都必须是有限数值，并限制在 [0,1] 内。浮点和向量选项按强度逐层线性插值，
     * 其他选项在强度达到 {@code blendThreshold} 时切换。运行时逐帧计算混合，设置值保持到下次修改，因而只需在任一值发生变化时调用。
     */
    public void setConfigLayerBlending(long handle, float strength, float blendThreshold) {
        checkInitialized();
        int result = RemixBridge.setConfigLayerBlending(handle, strength, blendThreshold);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("SetConfigLayerBlending failed", result);
        }
    }

    /**
     * 释放配置层的一个引用。释放最后一个引用时移除该层，下次计算选项时重新确定受影响的值，此后不得再用该句柄。
     */
    public void releaseConfigLayer(long handle) {
        checkInitialized();
        int result = RemixBridge.releaseConfigLayer(handle);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("ReleaseConfigLayer failed", result);
        }
    }

    /** @return 已加载的运行时提供配置层 API（版本至少为 0.9.0）时返回 true */
    public boolean isConfigLayersSupported() {
        checkInitialized();
        return RemixBridge.isConfigLayersSupported();
    }

    // ─── DXVK 互操作 ────────────────────────────────────────────────────

    public long dxvkCreateD3D9(boolean editorModeEnabled) {
        checkInitialized();
        long ptr = RemixBridge.dxvkCreateD3D9(editorModeEnabled);
        if (ptr == 0) {
            throw new RemixException("dxvk_CreateD3D9 failed", ErrorCode.GENERAL_FAILURE);
        }
        return ptr;
    }

    public void dxvkRegisterD3D9Device(long d3d9Device) {
        checkInitialized();
        int result = RemixBridge.dxvkRegisterD3D9Device(d3d9Device);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("dxvk_RegisterD3D9Device failed", result);
        }
    }

    public long[] dxvkGetExternalSwapchain() {
        checkInitialized();
        return RemixBridge.dxvkGetExternalSwapchain();
    }

    public long dxvkGetVkImage(long surface) {
        checkInitialized();
        return RemixBridge.dxvkGetVkImage(surface);
    }

    public void dxvkCopyRenderingOutput(long destination, int type) {
        checkInitialized();
        int result = RemixBridge.dxvkCopyRenderingOutput(destination, type);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("dxvk_CopyRenderingOutput failed", result);
        }
    }

    public void dxvkSetDefaultOutput(int type, float r, float g, float b, float a) {
        checkInitialized();
        int result = RemixBridge.dxvkSetDefaultOutput(type, r, g, b, a);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("dxvk_SetDefaultOutput failed", result);
        }
    }

    public void dxvkSetDefaultOutputNormals() {
        dxvkSetDefaultOutput(COPY_OUTPUT_NORMALS, 0, 0, 0, 1);
    }

    public void dxvkSetDefaultOutputFinalColor() {
        dxvkSetDefaultOutput(COPY_OUTPUT_FINAL_COLOR, 0, 0, 0, 1);
    }

    public void dxvkSetDefaultOutputGUI() {
        dxvkSetDefaultOutput(COPY_OUTPUT_GUI, 0, 0, 0, 1);
    }

    // ─── 内部方法 ───────────────────────────────────────────────────────

    private void checkInitialized() {
        if (!initialized) {
            throw new RemixException("RemixAPI not initialized", ErrorCode.NOT_INITIALIZED);
        }
    }

    public boolean isInitialized() {
        return initialized;
    }

    // ─── Tracy 性能分析 ─────────────────────────────────────────────────

    static void markNativeRuntimeUnavailable() {
        nativeLoaded = false;
    }

    public static long tracyBegin(String name) {
        if (!nativeLoaded) {
            return 0L;
        }
        return RemixBridge.tracyZoneBegin(name);
    }

    public static void tracyEnd(long ctx) {
        if (!nativeLoaded) {
            return;
        }
        RemixBridge.tracyZoneEnd(ctx);
    }

    public static void tracyThreadName(String name) {
        if (!nativeLoaded) {
            return;
        }
        RemixBridge.tracySetThreadName(name);
    }

    public static void tracyPlot(String name, double value) {
        if (!nativeLoaded) {
            return;
        }
        RemixBridge.tracyPlot(name, value);
    }

    public static void tracyMessage(String message) {
        if (!nativeLoaded) {
            return;
        }
        RemixBridge.tracyMessage(message);
    }

    public static void tracyFrameMark(String name) {
        if (!nativeLoaded) {
            return;
        }
        RemixBridge.tracyFrameMark(name);
    }

    public InteropInfo dxvkGetInteropInfo() {
        checkInitialized();

        InteropInfo interopInfo = new InteropInfo();
        int result = RemixBridge.dxvkGetInteropInfo(interopInfo);
        if (result != ErrorCode.SUCCESS) {
            throw new RemixException("dxvkGetInteropInfo failed", result);
        }

        return interopInfo;
    }
}
