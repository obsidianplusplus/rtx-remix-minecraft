# 渲染故障诊断

[English](RENDERING_DIAGNOSTICS.md) · **简体中文**

先阅读[结构与约束](../AGENTS.md#architecture)。本页说明症状和资源归属。计数器见[基准测试](../tools/docs/BENCHMARKING.zh-CN.md)，采集分析见[性能分析](../tools/docs/PROFILING.zh-CN.md)。

## 世界切换

加入和断开通知不保证配对。断开事件在连接关闭时触发。服务器通过 `EnterReconfigurationS2CPacket` 重新配置时，游玩处理器切成配置处理器，`client.world` 清空，连接仍保留，恢复后又触发加入。模组服务器和切换后端的代理都可能这样做，集成服务器不走这条路径。

此时不会执行 `MinecraftClientRuntime` 的断开清理，不能假定渲染器世界、基准测试、相机会话和世界配置层已重置。世界为空时隐藏保留地形，丢弃准备好的粒子数据。加入处理器要像区域注册表和 `ConfLayerDriver.onWorldJoin` 那样先释放旧会话，再建立新会话。

把切换任务交给客户端执行器，执行时重查会话。空世界没有正常渲染提交，只让渲染钩子读取标志可能把清理拖到新世界的第一帧，破坏刚初始化的原生资源。

## 重新捕获地形

由 `MinecraftRuntime.rebuildLoadedTerrain()` 按顺序完成。

1. 用 `ChunkManager.clear()` 清除 Remix 地形。
2. 在 `WorldRenderer.reload()` 丢弃区段槽位前对 `builtSections(client)` 取快照，随后重载原版地形。
3. 调用 `recaptureTerrainForRemix(client, built)` 显式将快照中的区段重新入队。

RTX 开关、材质或纹理重载和 `/rtx reload` 共用这套约定。只清理会留下空场景，单独重载只覆盖当前遮挡图能到达的区段。重入队恢复原先构建的集合，包括同一世界上次已接收、仍待处理的工作。不要扩大为所有已加载区段，否则会多捕获并额外占用内存。

一次设置事务只重新捕获一次。成本高时先调查页面大小、原生工作和容量。队列等待与两道释放条件见[调优](TUNING.zh-CN.md#地形捕获)。

## 方块光源与资源重载

`BlockLightRuleManager` 合并 `BlockLightDefaults` 内置规则和资源包 `rtx_remix/block_lights/` 下的规则。每个 `BlockLightKey` 由位置、规则 ID 与光源索引构成，唯一对应一个 `RemixLight`。同一方块可产生多个光源，不做聚类。`TerrainState` 维护区段光源集合及连通范围，`ChunkManager.draw` 执行并统计剔除结果。规则写法见[资源包](RESOURCE_PACKS.zh-CN.md)。

`BlockLightDefaults` 和 `BlockLightIntensityControls` 必须同步调整。重载构建目录时，`validateBuiltInRules` 会校验规则 ID 和控件 ID 集合。不一致会抛错，游戏可能清空已选资源包并退回标题页，快速进入存档则一直等不到世界。先查 `logs/latest.log`，启动器超时只是后果。`BlockLightIntensityControlsTest` 可检查独立映射，不能代替游戏注册表初始化。

## 实体几何与运动

`EntityRenderDispatcher` 为每种实体复用渲染器和可变模型，只有渲染线程可访问。并行收集会同时修改部件角度。

模型部件是刚体，枢轴应进入实例变换。骨骼蒙皮增加 CPU 网格工作却不改变顶点。直接改用 `RemixAPI.drawInstanced` 也可能使运行时从同一实例数组计算前后帧变换，导致零运动和去噪拖影。改变提交方式前检查对应运行时的历史变换行为。每个刚体部件一个实例时，`Ent.Draws` 接近 `Ent.Bones` 属正常，网格池失效应看 `Ent.MeshCreates`。

扁平物品用不透明像素矩形代替完整双面。射线穿过透明像素后沿法线偏移若干浮点单位重新出发，可能跳过手持火焰等极近表面，露出一条背景细线。偏移随相对 `RenderOrigin` 的位置增大。第一人称还受 `RemixFirstPersonPass.VIEW_MODEL_SCALE` 影响。分别在原点附近和数千格外复现，或与 `-Drtxremix.renderOrigin=false` 对比。超过 `RemixCapturingConsumer.MAX_CARD_FACE_RECTS` 的精灵仍使用整面和透明射线重启。

## 材质更新与表面容量

`RemixMaterialStore.update` 使用 `UpdateMaterial` 就地更新材质，地形页和池化网格保留已有句柄。日月星辰不透明度、云色和点亮信标透镜走这条路径。销毁重建会使已写入的句柄失效，需要重新捕获。

接口返回成功也可能没有画面变化。运行时可能警告并拒绝类型或精灵表布局变化，更新还依赖 GPU 常驻场景。移除重捕获前必须在游戏验证。实现由 `packman/remix-sdk.packman.xml` 锁定，仓库单元测试不会运行该原生实现。

模组创建的材质参数不会自动成为 `rtx.*` 选项。`SetConfigVariable` 只接受已注册的选项和动态命名空间合法键。没有公开对应变量的参数应由模组自己解析和管理。

每帧的 `drawInstance` 可能返回成功，但因没有空闲表面槽而丢弃天空、云、方块轮廓或粒子。`Cloud.Draws` 只统计调用次数。天空和云提交较晚，负载高时断续消失应优先查原生日志。

在游戏目录 `rtx-remix/logs/remix-dxvk.log` 中搜索 `GPU-resident scene exceeded its fixed surface capacity`，该警告每进程仅出现一次。保留地形和实体的添加失败会通过 `sceneInstanceAdd` 报出。旧资源还在等待释放时新资源大量涌入，即使稳态占用低也可能耗尽容量。容量由原生运行时决定，不应在模组里写死。

## 区分捕获与着色

用[调试视图](GETTING_STARTED.zh-CN.md#调试视图)分别观察纹理坐标、法线、自发光和网格标识。输入中已经能看到的异常通常与捕获或原生解析有关，只有最终图像异常时再检查着色与去噪。报告中附玩家坐标，并固定机位、设置和资源包。另见[可重复的画面对照](../CONTRIBUTING.zh-CN.md#画面对照)。
