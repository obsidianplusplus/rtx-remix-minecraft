# 开发调优

[English](TUNING.md) · **简体中文**

本页供开发者排查性能和试验配置。日常游玩请先用[游戏内设置](SETTINGS.zh-CN.md)。

## 如何传入属性

启动前在实例或启动配置的 JVM 参数中添加 `-D键=值`，更改后重启。开发启动器从本地忽略的 `tools/config.local.json` 读取 `launch.jvmArgs`。属性一般在启动或首次使用时读取，有些还会再次读取。默认值、范围和非法值处理以表中所属类为准。若键名没有另行注明，大小用字节，时长用纳秒。

## 地形捕获

原版区块工作线程捕获区段几何，通过有界队列交给渲染线程。以下属性控制同时在途的工作和等待行为。

| 属性 | 作用 | 所属类 |
| --- | --- | --- |
| `rtxremix.chunk.sectionBuilders` | 原版并行区段构建数。按逻辑 CPU 各分配一个缓冲可能在跨区块时形成尖峰 | `SectionBuildConcurrency` |
| `rtxremix.blockDataQueue.maxPendingItems` | 排队的区段捕获数量上限 | `BlockDataQueue` |
| `rtxremix.blockDataQueue.maxPendingBytes` | 排队捕获字节上限 | `BlockDataQueue` |
| `rtxremix.blockDataQueue.maxDrainItems` | 每次渲染线程排空的捕获数 | `BlockDataQueue` |
| `rtxremix.blockDataQueue.maxDrainBytes` | 每次排空字节数 | `BlockDataQueue` |
| `rtxremix.blockDataQueue.publishWaitBudgetNs` | 尝试先进先出淘汰前的首次等待预算，预留容量可能延长总等待 | `BlockDataQueue` |
| `rtxremix.chunk.localBatchPacing` | 捕获中分批发送集成服务器区块，false 恢复原版每刻单批 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localBatchBudgetMs` | 每刻分配给渲染线程应用区块的实测毫秒预算 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localBacklogBudgetMs` | 有积压时允许提升到的毫秒上限 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localBatchBacklogDivisor` | 按每积压多少区块增加一个区块预算 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localBatchMaxChunks` | 单批区块数量上限。与时间预算取先到者，避免后续重建挤在同帧 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localBacklogMaxChunks` | 有积压时批量数量上限 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localUnloadPacing` | 将卸载与新数据错开。false 立即发送，关闭批次节流也会停用 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.localUnloadBudgetMs` | 每刻渲染线程处理卸载的实测毫秒预算 | `LocalChunkBatchPacing` |
| `rtxremix.chunk.neighbourReflagFilter` | 若邻区段上次构建已包含新列，跳过加载和光照触发的重复重建标志。false 恢复原版。普通方块更新与当前列不变 | `NeighbourReflagFilter` |
| `rtxremix.light.vanillaSnapshot` | true 每轮克隆区段映射。false 捕获期间直接发布实时映射，要求仅渲染线程读客户端光照 | `ClientLightSnapshotPolicy` |
| `rtxremix.light.vanillaSurfaceScan` | true 从区块顶部扫描天光。false 从数据包 WORLD_SURFACE 高度开始，跳过空对空。发送端高度图不可信时可改为 true | `SkyLightSurfaceScanPolicy` |
| `rtxremix.vanillaVisibilityWalk` | true 使用原版可见性遍历，便于与无分配实现对照 | `ChunkRenderingDataPreparerMixin` |
| `rtxremix.logVisibleSet` | 完整遍历结果变化时记录大小和位置哈希，配合同一路线对照 | `ChunkRenderingDataPreparerMixin` |
| `rtxremix.joinHold` | 进入世界短暂保留下载地形画面，隐藏首批网格、管线和 BLAS 成本。false 禁用 | `JoinBurstHold` |

`BlockDataQueue.acquireCapacity` 首轮默认等待 500 毫秒，最低 50 毫秒，再尝试按先进先出淘汰。已预留但尚未入队的容量不能淘汰，只要捕获仍有效，就按 50 毫秒继续等并重试。初始预算不限制总时长。渲染线程是唯一消费者，同步构建不会等待。

默认上限 512 项、128 MiB。若被淘汰的区段仍驻留，通过 `BuiltChunk.scheduleRebuild` 每帧最多重新标记 128 项，计入 `Chunk.CaptureEvicted`。实际限制见队列和 `ChunkManager`。

## 地形组装与发布

低并发执行器把区段缓冲合并成区块列的网格页。渲染线程按每帧预算发布新页、回收旧页。

| 属性 | 作用 | 所属类 |
| --- | --- | --- |
| `rtxremix.chunk.meshBuildThreads` | 区块列合并线程数 | `ChunkManager` |
| `rtxremix.chunk.maxPendingBuilds` | 同时尚未完成的合并数量 | `ChunkManager` |
| `rtxremix.chunk.maxPendingMeshBytes` | 已合并但未安装的几何字节数 | `ChunkManager` |
| `rtxremix.chunk.installBudgetNs` | 每帧安装区块列的时间预算 | `ChunkManager` |
| `rtxremix.chunk.maxInstalledColumnsPerFrame` | 每帧发布列数 | `ChunkManager` |
| `rtxremix.chunk.columnStreamSettleFrames` | 发布前等邻列稳定的帧数 | `ChunkManager` |
| `rtxremix.chunk.columnStreamMaxWaitFrames` | 等待帧数硬上限 | `ChunkManager` |
| `rtxremix.chunk.maxSectionRemovalsPerFrame` | 每帧延迟移除区段数 | `ChunkManager` |
| `rtxremix.chunk.maxSectionRemovalValidationsPerFrame` | 每帧区段移除验证数 | `ChunkManager` |
| `rtxremix.chunk.maintenanceBudgetNs` | 每帧维护时间预算 | `ChunkManager` |
| `rtxremix.chunk.maxColumnUnloadsPerFrame` | 每帧处理的卸载列数 | `ChunkManager` |
| `rtxremix.chunk.meshPageBytes` | 单个地形网格页的字节上限 | `BlockMeshBuilder` |
| `rtxremix.chunk.meshRetireBudgetNs` | 每帧回收旧页的时间预算 | `TerrainAssetRetirementQueue` |
| `rtxremix.chunk.meshRetireSoftCount` | 开始施加反压的排队数量 | `TerrainAssetRetirementQueue` |
| `rtxremix.chunk.meshRetireHardCount` | 强制排空的排队数量 | `TerrainAssetRetirementQueue` |
| `rtxremix.chunk.meshRetireSoftBytes` | 开始施加反压的字节数 | `TerrainAssetRetirementQueue` |
| `rtxremix.chunk.meshRetireHardBytes` | 强制排空的字节数 | `TerrainAssetRetirementQueue` |

`TerrainAssetRetirementQueue.retirementBackpressured()` 用带回差的数量或字节阈值限制列卸载、区段删除和残留检查。`retirementBytesBackpressured()` 仅在达到字节硬上限（目前 512 MiB）时暂停安装。分开判断可避免身后地形的释放阻塞前方发布。

受实际时间预算限制的循环中不要每次调用原生接口都读时钟。额外开销会直接消耗预算，又可能不明显地出现在采样热点中。单次计时使用 `ProfileScope`，逐帧统计用不读时钟的 `TerrainNativeCallStats`。

## 方块光源

创建、更新和销毁均由渲染线程执行。已有光源每帧根据相机所在区段的连通范围及亮度与距离决定是否绘制，被剔除并不代表销毁。

| 属性 | 作用 | 所属类 |
| --- | --- | --- |
| `rtxremix.chunk.maxLightOpsPerFrame` | 每帧创建、更新与销毁操作总数 | `ChunkManager` |
| `rtxremix.chunk.lightBudgetNs` | 每帧处理这些操作的时间预算 | `ChunkManager` |
| `rtxremix.chunk.maxPendingLightOps` | 触发反压前的光源排队数 | `ChunkManager` |
| `rtxremix.light.floodSliceNs` | 连通范围重建每帧可用时间。跨帧填充第二个集合，完成后切换。时间片越大完成越快，每帧开销也越大 | `TerrainState` |

## 实体、纹理与粒子

| 属性 | 作用 | 所属类 |
| --- | --- | --- |
| `rtxremix.entity.meshCache.maxEntries` | 池中保留的可重用实体网格数 | `RemixEntitySubmitter` |
| `rtxremix.dynamicTextureCache.maxEntries` | 存放皮肤和字形页的动态纹理缓存项数 | `DynamicTextureCache` |
| `rtxremix.directBufferPool.maxBytes` | 空闲直接缓冲池字节上限，0 关闭池化 | `DirectBufferPool` |
| `rtxremix.waterRapids.spawnBudgetPerTick` | 每刻急流附近泡沫和水雾粒子生成数，0 关闭 | `WaterRapidParticleSpawner` |
| `rtxremix.particles.fastAirCollision` | 扫过的单元均为空气时走快速路径，false 关闭 | `ParticleStateMixin` |
| `rtxremix.particles.fastAirCollisionMaxBlocks` | 快速碰撞检查允许扫过的最大单元数 | `ParticleStateMixin` |

## 性能采集与诊断

| 属性 | 作用 | 所属类 |
| --- | --- | --- |
| `rtxremix.benchmark.jfrPath` | 基准结果写出前刷新的 JFR 文件。非空自动开启 Java 阶段事件 | `ProfileScope`, `BenchmarkController` |
| `rtxremix.profile.javaPhases` | 在 JFR 中记录 Java 阶段事件，有 JFR 路径时强制启用 | `ProfileScope` |
| `rtxremix.profile.tracyJavaZones` | 把阶段映射到 Tracy 区域，默认跟随 Java 阶段，也可单独设 true | `ProfileScope` |
| `rtxremix.profile.tracyJavaMaxDepth` | Tracy 区域嵌套深度，-1 不限 | `ProfileScope` |
| `rtxremix.profile.clientTasks` | 在已启用阶段事件时记录客户端任务 | `ProfileScope` |
| `rtxremix.profile.clientTaskSlowThresholdNs` | 超过阈值的任务单独写入 JFR | `ProfileScope` |
| `rtxremix.crashDumpDetail` | true 在小型转储中包含线程栈指向的内存，可能含启动参数与访问令牌，务必保密 | `RemixRenderer` |
| `rtxremix.debug.entityTypeSummary` | 周期性按实体类型统计捕获。每帧有额外查表、排序和格式化开销 | `RemixEntityPass` |
| `rtxremix.forwardRemixFaults` | 在 x64 将 Remix 调用内的致命错误交给原生报告器。false 由 HotSpot 写 hs_err_pid*.log 并保留 Java 调用栈，不发送运行时报告 | `RemixRenderer` |
| `rtxremix.debug.faultInRemixCall` | 仅限隔离测试。呈现 120 帧后触发崩溃，runtime 验证 d3d9.dll 路径，jvm 验证 HotSpot 路径。测试时可用不可达的 RTX_SENTRY_TEST_DSN 保留本地报告 | `RemixRenderer` |
| `rtxremix.renderOrigin` | 以相机附近原点为参照提交位置，避免远处坐标失精。false 改用世界坐标以对比伪影 | `RenderOrigin` |

Tracy 区域只在支持 Tracy 的运行时中出现。任何运行时都可使用 JFR。

## 原版工作线程池

`Worker-Main` 由区段构建、区块加载、光照和资源重载共享。大量工作线程会与渲染线程竞争 CPU，只限制区段构建并不够。`WorkerPoolPolicy` 取 8 与逻辑处理器数减 1 的较小值，至少为 1。`RemixMixinPlugin` 在加载共享 Mixin 配置时设置 `max.bg.threads`，早于 `net.minecraft.util.Util` 的静态初始化。显式指定 `-Dmax.bg.threads=N` 时保留用户值。

## Gradle 透传参数

架构选择作用于所有选中的加载器。下表的游戏运行参数只作用于 Fabric 的 `runClient` 任务，不影响其他加载器或开发工具启动的客户端。

| 名称 | 用途 |
| --- | --- |
| `-PmcVersion=<version>` | 从清单选游戏目标 |
| `-Ploader=<loader-id>` | 只配置并构建一个加载器 |
| `-Parch=win64` or `-Parch=arm64` | 只打包所选原生架构 |
| `-PrtxPreset=<low\|medium\|high\|ultra>` | 通过 rtxremix.preset 临时设置画质档 |
| `-PmcQuickPlayServer=<host:port>` | 启动后加入服务器 |
| `-PbenchmarkJfrPath=<file.jfr>` | 启动 JFR，设置基准 JFR 路径并打开阶段事件 |
| `-PbenchmarkTracyJavaMaxDepth=<n>` | 传入 Tracy Java 深度，要求已指定 JFR 路径 |
| `-PbenchmarkJfrThrowables=true` | 采集抛出异常和错误的事件 |
| `-PbenchmarkQuickPlayWorld=<name>` | 启动后载入指定单人世界 |

基础版本取自 `project-state.json` 的 `mod.version`。构建版本还附加时间戳、短提交哈希和工作区修改标记。

## JVM 参数

[Fabric 构建配置](../versions/1.21.1/fabric/build.gradle)里的 `loom.runs.client.vmArgs` 与[安装器](../packaging/installer.ps1)的 `RECOMMENDED_JVM_ARGS` 应在同一提交中保持无条件参数一致。基准和分析专用参数仅按需加入。如果更改推荐参数，必须将旧值追加到 `PREVIOUS_RECOMMENDED_JVM_ARGS`，以便升级识别旧版写入的形式。`tools/tests/benchmark/test_installer_prism_jvm.py` 会根据 Git 历史检查。

安装器会识别自己以前写入的参数，用户修改过的值在未同意替换时保留。Prism 实例内 `rtx-remix-installer.json` 还记录安装器管理的内存值。官方配置直接使用完整推荐参数。Prism 要求把 `-Xmx` 和 `-Xms` 移出参数并写到实例内存设置，已有自定义内存值优先。否则 Prism 在内存至少 6 GiB 的机器上全局默认最大值为 4096 MiB。

开发工具每次启动把推荐参数、`launch.jvmArgs`、本次预设和录制参数依次写到 `instance.cfg`，最后出现的最大与初始堆大小移至内存设置。可在忽略的 `tools/config.local.json` 中配置。

```json
{
    "launch": {
        "jvmArgs": ["-Drtxremix.vanillaVisibilityWalk=true", "-Drtxremix.logVisibleSet=true"]
    }
}
```

这些参数也影响基准测试，用完应移除。Prism 会从游戏环境清除 `JAVA_TOOL_OPTIONS`，工具检测到它会给出提示。`RTXREMIX_*` 和 `DXVK_*` 等变量仍可传递。

支持的 Windows 架构沿用 1.21.1 的 2 GB 堆和 G1GC。上游 N1X 测量中未出现分代 ZGC 的大帧时间尖峰。无论垃圾收集器如何，降低分配量仍能减少与渲染线程的竞争。

Intel 驱动兼容参数必须逐字保留。

```
-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump
```

它使 `javaw.exe` 和 `minecraft.exe` 出现在驱动检测的进程命令行上。仓库没有开启 `-XX:+HeapDumpOnOutOfMemoryError`，这里不会自动写出堆转储。不要改写这个文件名。

## 游戏目录文件

所有路径相对于配置或实例实际游戏目录。开发版便携 Prism 使用 `run-prism/instances/rtx-remix-dev/.minecraft`。

| 名称 | 用途 |
| --- | --- |
| `remix-sdk/` | 模组管理，完整解压时替换。目录或 d3d9.dll 缺失时下次启动恢复 |
| `rtx.conf` | 模组管理。完整解压替换，其他时候仅在缺失时恢复 |
| `.rtx-remix-version` | 记录版本和架构。删除会强制重新解压运行时与 rtx.conf，保留作者配置 |
| `remix-sdk.old-*/` | 升级时旧运行时被锁定留下的副本，后续会尝试清理 |
| `rtx-remix/mods/minecraft-logic/` | 作者配置。启动时补齐缺失文件、更新未修改的旧默认值，保留编辑。删除随附文件会恢复默认 |
| `textures/` | 随附 DDS 纹理。完整解压时替换，缺失时补齐，保留其他文件 |
| `config/rtxremix.json` | 设置页关闭时写入。删除重置全部设置 |
| `camera-paths/<world-key>/` | 个人录制，删除会丢失 |
| `benchmark/` | 测试触发、心跳、结果和截图。按需归档 |
| `saves/<world>/rtx-remix/confs/` | 地图配置，加入世界时读取，属于存档 |
| `saves/<world>/data/rtx_remix_zones.dat` | 世界区域定义，删除会失去该存档的区域 |
| `logs/latest.log` | 游戏和模组的诊断日志，报告前先复制 |

## 资源包输入

纹理、材质图和方块光源规则从资源包提供。格式见[资源包制作](RESOURCE_PACKS.zh-CN.md)。
