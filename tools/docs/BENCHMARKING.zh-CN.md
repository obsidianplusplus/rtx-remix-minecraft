# 基准测试

[English](BENCHMARKING.md) · **简体中文**

本指南介绍如何在同一场景下测量代码改动带来的开销，保存逐帧数据、JFR 和 Tracy 记录，并从本地面板比较结果。世界、相机、每个世界的配置和下载方法见[测试素材](BENCHMARK_FIXTURES.zh-CN.md)。

> [!WARNING]
> `run` 和 `screenshots refresh` 会在整台机器上强制结束所有 `java.exe`、`javaw.exe` 和 `capture.exe` 进程，可能中断其他游戏、IDE、Gradle 和采集任务。请先保存工作，在独占机器上运行。只检查配置时用 `doctor` 或 `run --dry-run`。交互式 `launch` 和 `world launch` 不会进行这项全机清理。

## 快速开始

从仓库根目录运行。默认配置固定了一个带 `benchmark` 相机的演示世界，首次使用会下载世界和美术包。

```batch
tools\rtx.bat run --runs 1
tools\rtx.bat open
```

如需测量自己的存档，先按[素材指南](BENCHMARK_FIXTURES.zh-CN.md)导入存档、录好相机，再指定世界、版本、镜头和资源包。

```batch
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none
```

工具使用 Python 3.15 以上版本和 uv 0.13 以上版本，共享 `tools/.venv/` 和 `tools/uv.lock`。在 `tools/` 下也可执行 `uv run rtx` 或 `uv run python -m rtx_tools`。不带参数的 `tools\rtx.bat` 打开[启动面板](LAUNCHER.zh-CN.md)。

上述示例默认使用 release 运行时和 JFR，未指定画质预设。正式比较应显式选定相同预设。原生 Tracy 采集需使用 `--sdk-variant tracy`，并准备启用了 Tracy 的本地运行时，或能访问已配置的下载服务。

本仓库通过独立 Prism 实例构建并安装适合本机架构的自包含 JAR，内含与通用双架构 JAR 对应的运行时。准备阶段即使收到 `--no-build` 也会清除旧的解压标记，`NativeExtractor` 会在进入世界前安装随包运行时，避免沿用其他测试的版本。其他启动器的预处理可能不同。Tracy 测试继续使用轻量开发 JAR 并单独部署 SDK，不生成 Tracy 发行 JAR。游戏使用当前 Prism 配置的 Microsoft 账号，必要时运行 `tools\rtx.bat prism signin`，详见[开发环境](../../docs/GETTING_STARTED.zh-CN.md)。

## 一次测试的流程

Python 执行器位于 `tools/src/rtx_tools/benchmark/`，负责解析配置、获取 SDK、构建、部署、启动和监控，最后汇总结果。游戏内的 `BenchmarkController` 负责读取触发文件、预热、沿路径采样、截图、报告进度和退出。下文的 `<gameDir>` 指本仓库 Prism 实例的游戏目录。

| 文件，相对于 `<gameDir>/benchmark/` | 写入方 | 内容 |
|---|---|---|
| `auto_benchmark.json` | 执行器 | 本轮模式、相机、帧数、截图计划及是否自动退出 |
| `results/benchmark_status.json` | 模组 | 状态、阶段、当前帧和地形计数器 |
| `results/benchmark.json` | 模组 | 本轮最终数据 |

每轮按以下顺序执行。

1. 清空 `benchmark/results/`，部署世界副本、`cameras/` 和资源包，将渲染设置写入 `options.txt`。
2. 写触发文件。必填的 `benchmarkWorld` 是报告中的世界名，也是默认存档目录名。执行器设置 `benchmarkSave=rtx-benchmark` 来打开测试副本。手工选择本地世界可省略此覆盖，用单个目录名指定 `benchmarkWorld`。执行器还会写入素材中 `cameras/` 的绝对路径 `cameraCanonicalDirectory`，模组允许省略此项。
3. 将 JVM 参数写入实例，用 Prism、实例 ID 和账号启动 QuickPlay，跟踪游戏 JVM。便携版另传 `--dir <checkout>\run-prism`，安装版使用自身配置目录。启用 Tracy 时同时监视采集进程。
4. 模组在 tick 循环里发现触发文件，等待原版 QuickPlay 载入世界。上次未关闭的客户端可能先消费触发文件。
5. 加入世界时进入 `WARMUP` 并写入首次状态。加载屏幕仍显示时帧数保持 0，之后才累计 `warmupFrames` 个渲染帧。`JoinBurstHold` 只在加入时短暂等待，后续仍可能加载地形。
6. 进入 `RECORDING`，以虚拟 60 Hz 采样，记录每帧耗时及计数器，按计划截图。`metadata.frameTimeSource` 标明计时来源。
7. 写出结果并等待 `postResultExitDelaySeconds`，让分析器排空缓冲，再退出。
8. 执行器轮询结果、致命日志、[进度停滞](#停滞监控)和进程退出，以最先发生的事件为准。结果、日志、分析记录和截图复制到 `tools/results/<timestamp>/run_N/`，再生成 `profile-data.json`、汇总和 `manifest.json`。

## 命令

以下命令均接在 `tools\rtx.bat` 后。

| 命令 | 用途 |
|---|---|
| `run [--world W] [--camera C] [--runs N]` | 本地默认运行一轮，`--ci` 采用配置次数，`--runs N` 优先。 |
| `run --dry-run` | 只解析执行计划。 |
| `run --ci` | 采用 CI 的轮数和分析器写盘等待时间。 |
| `run --resource-pack SPEC` | 临时指定资源包。 |
| `run --strip-entities` | 从测试副本移除存档实体。 |
| `launch` / `world launch <world>` | 启动交互式游戏。 |
| `prism signin` | 打开选定的 Prism 配置，登录拥有游戏的 Microsoft 账号。 |
| `world list` / `versions` / `fetch` / `import` / `update` | [维护测试素材](BENCHMARK_FIXTURES.zh-CN.md)。 |
| `camera list <world>` | 列出文件名，不验证格式。 |
| `screenshots list` / `refresh [NAME ...]` | 列出静态镜头，或重新截取指定镜头。 |
| `resourcepack fetch` / `versions` | 获取美术包，列出固定版本与本地版本。 |
| `sdk status` / `local [--path PATH]` / `restage` / `packman` | 查询、选择或刷新 SDK 来源。 |
| `doctor [--json]` | 检查配置、世界、相机、Java 架构、启动器和登录、SDK，如选 Tracy 还会检测相应工具。 |
| `list` / `show` / `compare` / `open` / `catalog` | 查看、比较或索引结果。 |
| `annotate <run> --tag T --note "..."` | 给结果加标签和备注。 |
| `prune --older-than 14d` / `prune --keep 1` | 预览要清理的结果，加 `--yes` 才执行。 |
| `delete <run>` | 删除这次结果。 |
| `check [--fix] [--tests]` | 运行共享 Python 工具项目的格式、静态和类型检查。 |

`doctor` 和 `run --dry-run` 不会下载 SDK、部署世界、打开 Prism、启动游戏或创建结果目录。未登录有游戏所有权的账号等问题会让 `doctor` 失败。`check` 依次运行锁定版本的 Ruff 格式检查、静态检查和 ty 类型检查，`--tests` 增加 pytest，`--no-types` 跳过 ty，`--fix` 写入格式化和安全修复。

`run`、`launch`、`world launch` 在本仓库已有客户端运行时拒绝启动，避免抢占触发文件或锁住 `saves/rtx-benchmark/session.lock`。`BENCHMARK_SKIP_LIVE_CLIENT_CHECK=1` 只绕过这项检查，**无法关掉全机清理**。如果需要登录，交互运行会打开 Prism 后停止，`run --ci` 直接停止。选中的 Prism 配置正在使用时也会停止，以免现有进程接管启动却忽略参数。

每次命令行启动都会把游戏目录中旧的 `javaw.dxvk-cache`、`java.dxvk-cache`、`nrc_session_log.txt` 和 `metrics.txt` 移至 `run-state-aside/<timestamp>/`。`runner.py` 中的 `STALE_RUNTIME_STATE_FILES` 和 `RUN_STATE_ASIDE_KEEP` 定义清单和保留数量，当前保留五组。排查崩溃要保存这些旧日志，单凭退出码 `-1073741819` 无法确定原因。SDK 默认按 Java 和主机架构选择，确认要覆盖检测时才设置 `BENCHMARK_ARCH=arm64`。

### 常用操作

已有本地世界和相机时，先检查，再预览，最后执行一轮并打开报告。

```batch
tools\rtx.bat doctor --world MyWorld --camera benchmark
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none --dry-run
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none --runs 1 --open
```

`doctor` 没有 `--version` 和 `--resource-pack`，使用已配置的版本和选定世界。若有多个本地版本，在 Git 忽略的 `tools/config.local.json` 指定版本。关闭美术包用 `resourcePack.mode` 的 `none`。`run --dry-run` 支持上述临时覆盖。新工作树需另备完整的 `tools/assets/worlds/` 和 `tools/assets/resourcepacks/` 或导入存档，Tracy 工具也单独获取。

测量本地 dxvk 构建前先部署 `_output` 快照。`sdk.autoRestage` 默认检测并刷新有变化的来源。`tools\rtx.bat sdk auto-restage off` 改为仅警告并继续使用旧快照，没有逐次禁用的参数。本地覆盖对两种运行时都生效，选择 release 不会移除已编入 DLL 的 Tracy 插桩。参见[SDK 来源](../README.zh-CN.md)和[启动器](LAUNCHER.zh-CN.md)。

在改动前、改动后分别执行下面两条 `run`，然后用 `open` 选取两组结果。

```batch
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none --preset high --runs 3 --tag local --note "before terrain queue change"
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none --preset high --runs 3 --tag local --note "after terrain queue change"
tools\rtx.bat open
```

单轮可发现较大的局部变化。若要报告帧耗时或长尾改善，每组至少运行三轮，比较目标区段自身的波动。`catalog.frame_resolution` 有两轮以上时用轮间均值计算 `summary.resolution`，单轮则使用轮内分批均值并标记 `lowerBound`，因为无法观察温度或会话漂移。95% 区间是估计值。不要混比 Tracy 与 release。

结果中可能包含主机名、Windows 用户名、部署者 `stagedBy` 以及 JVM 崩溃日志。分享前检查 `manifest.json`、面板和 `runClient.log` 并脱敏。

## 无人值守和脚本

- 使用目标工作树自己的 `tools\rtx.bat` 和 `gradlew.bat`。`benchmark/util.py` 相对工具自身定位配置、素材和输出。
- `--ci` 要求已固定世界，使用配置轮数和较长的分析器等待时间。仓库的 GitHub 工作流不运行 GPU 基准测试。发布数字时显式指定 `--runs`，留意绝对轮询超时。
- 预热按已渲染的帧数计数。远距离观察时，应检查地形是否已加载完。
- 实验 JVM 参数放在 `tools/config.local.json` 的 `launch.jvmArgs`。模组设置用 `render.modSettings`，Remix 设置用画质预设或 `RTXREMIX_EXTRA_RTXCONF`。
- `camera record` 需手动按 `R`。无人值守时在素材的 `cameras/` 下直接编写严格的版本 1 JSON，执行器会在下载 SDK、构建和启动前验证它。
- 交互启动时通过 JVM 参数开启的录制需要显式导出 JFR，见[性能分析](PROFILING.zh-CN.md)。

## 配置

配置按以下顺序递归合并，后者优先。

1. `tools/config.json` 提供世界与美术包版本、渲染默认值。
2. `tools/src/rtx_tools/benchmark/config.json` 提供轮数、分析和截图配置。
3. 可选的 `tools/config.local.json` 保存本地选择，SDK 自动刷新命令也只改这里。
4. 已选素材的 `config.json`。忽略其中的 `world`，防止改变世界选择。
5. 命令行选择。资源包和预设覆盖会在素材配置合并后再次应用。

换世界时去掉继承的 `version`、`camera` 和 `package`，换美术包时去掉其 `version`、`package`。`remote`、`mode`、`stageName` 等仍会合并。准备时再应用轮数、移除实体和 `config_for_run` 环境变量，用 `run --dry-run` 查看最终计划。

`screenshots.count` 在测量路径上均匀安排截图，当前为起点、终点及中间三处。`screenshots.frames` 可额外指定从 0 开始的测量帧序号。`ScreenshotRecorder` 在渲染结束后读取游戏帧缓冲。

### 文档截图

仓库未附静态镜头集。先在 `tools/config.local.json` 选择世界和资源包，`screenshots refresh` 使用共享配置，不会复用上次启动参数。以导入的无美术包世界为例。

```batch
tools\rtx.bat launch --world MyWorld --resource-pack none
```

在游戏中选好机位，调整时间和天气，记录镜头。

```text
/rtx shot mark village-night
```

关闭客户端，确认机器上没有其他 Java 或采集任务。列出镜头、刷新全部或只刷新一项。

```batch
tools\rtx.bat screenshots list
tools\rtx.bat screenshots refresh
tools\rtx.bat screenshots refresh village-night
```

触发器指定的 `shotSetDirectory` 下，`tools/assets/shots/docs.shots.json` 保存姿态、世界时间、天气、路径追踪及程序化云开关。镜头集与世界分开保存，复现时需保留对应存档和资产版本。

`refresh` 按渲染尺寸和预设部署世界，用 `stills` 触发器传入镜头名。模组传送服务端玩家以加载区块，设置场景、隐藏 HUD，并逐帧锁定机位和时间。传送后至少渲染 `screenshots.settleFrames` 帧，地形构建、就绪网格、捕获队列、待发布列和新到列连续空闲 `screenshots.quietFrames` 帧再截取。达到 `screenshots.maxSettleFrames` 时强制截取，以免河流或人群阻塞。三项回退值依次为 600、60、3600，加载界面不计帧。

在路径追踪结果进入帧缓冲后截图，等待所有 PNG 异步写入完成再退出。状态依次为 `stills:<name>` 和 `stills-complete`。镜头集无效或写入失败会报告 `stills-failed` 并停止。导出文件为 `build/screenshots/<name>.jpg`，长边最多 1600 像素，不放大，JPEG 质量 85。全量刷新还会更新同目录 `README.md` 的生成区并保留其他文字。部分刷新不改该文件。图像留在 `build/`，要在公开指南中引用时，可上传图像与来源信息至项目指定的 GitHub 讨论位置，使用返回的附件地址，重拍后同步更新。

### 测量场景

`run`、`launch` 和 `world launch` 都会在启动前将原版选项写入 `<gameDir>/options.txt`，将 `modSettings` 合入 `config/rtxremix.json`。未指定的设置保留，格式版本不兼容或解析失败时会替换文件。以下是共享默认值，可通过配置改变。`graphicsMode=1` 为高品质，两个剔除距离中的 0 代表跟随游戏视距。

```json
{
    "render": {
        "fullscreen": false,
        "overrideWidth": 1920,
        "overrideHeight": 1080,
        "renderDistance": 32,
        "simulationDistance": 12,
        "graphicsMode": 1,
        "fov": 90,
        "maxFps": 260,
        "vsync": false,
        "modSettings": {
            "dist.light": 0,
            "dist.entity": 0,
            "light.reach": 192
        }
    }
}
```

### 画质预设

`render.preset` 可设为 `low`、`medium`、`high` 或 `ultra`。执行器通过 `-Drtxremix.preset=<name>` 让模组仅为本次启动写入 `rtx.graphicsPreset`。省略或选 `Custom` 时交给 Remix，其他拼写错误会终止运行。

```batch
tools\rtx.bat preset list
tools\rtx.bat run --world MyWorld --camera benchmark --preset high
tools\rtx.bat launch --world MyWorld --resource-pack none --preset low
```

`--preset` 只覆盖一次。自动选择会随 GPU 和运行时版本变化，规则见对应 dxvk-remix 的 `rtx_graphics_preset.h`、`rtx_gpu_overrides.cpp` 和 `rtx_options.cpp`。每次换预设都要重新建立基线，记录实际档位、场景设置、SDK 变体和资产版本。

### 全屏分辨率

基准测试锁定配置中的尺寸，如 `1920x1080@60:24` 表示宽高、刷新率和位深。交互游戏保留“当前”显示模式。`load_config()` 为所有启动方式合并相同文件，由 `write_options(..., pin_display=)` 按操作决定是否固定尺寸。`validate_benchmark_display` 会拒绝捕获尺寸不符的结果。切换显示模式失败时游戏可能仍以 854×480 运行，不能只看窗口外观。

### 环境变量覆盖

每轮可以用环境变量覆盖合并后的配置，避免反复编辑文件。

| 变量 | 作用 |
|---|---|
| `BENCHMARK_RENDER_FULLSCREEN` | 以 `true` 或 `false` 覆盖全屏开关 |
| `BENCHMARK_RENDER_WIDTH`、`BENCHMARK_RENDER_HEIGHT` | 覆盖窗口宽高 |
| `BENCHMARK_WARMUP_LAP` | 预热时是否遍历完整路径 |
| `BENCHMARK_POLL_TIMEOUT_SECONDS`、`BENCHMARK_INTER_RUN_COOLDOWN_SECONDS` | 修改总轮询时限和两轮间隔 |
| `RTXREMIX_WINDOW_POS` | 在 Remix 启动前将窗口放在 `x,y`，使交换链在目标显示器上创建，坐标可为负 |
| `RTXREMIX_EXTRA_RTXCONF` | 用 `key=value;key2=value2` 在启动前写入 Remix 设置，例如 `rtx.dlfg.enable=True` |

最后两项由模组读取，手动启动也生效。额外配置通过 `SetConfigVariable` 写入优先级最高的用户设置层，会覆盖 `rtx.conf` 和[游戏环境配置](../../packaging/rtx-remix/mods/minecraft-logic/README.md)的同名键。Remix 拒绝某个键时会中止渲染器初始化。模组随后重新应用已保存的设置与预设，请通过 `modSettings`、设置菜单或 `--preset` 控制这些选项。

`gradle_env()` 复制父进程环境并按需补充 `JAVA_HOME`。Prism 会将 `RTXREMIX_*` 和 `DXVK_*` 传给客户端，但会移除 `JAVA_TOOL_OPTIONS`。实验参数如 `-Drtxremix.*=...` 应填入 `launch.jvmArgs`，删除前会影响本工作树的所有启动。在 Windows 上 Python 会把环境变量名转成大写，`ORG_GRADLE_PROJECT_someCamelName` 传到 Gradle 后可能失配，应通过命令构造显式传入支持的 `-P` 参数。`/rtx` 的 `entities`、`blockentities`、`particles`、`world`、`sky` 无同名 JVM 参数，需要持久设置时查 `RtxSettingsFactory`。

默认预热 600 帧。长视距时要检查状态里的 `terrain.captureQueue`、结果的 `Chunk.CaptureQueue` 和缺失区段数。单帧队列为空不能证明沿途所有位置都已载入。开启 `warmupLap` 会先沿整条路线移动，再回到起点等待，适合测稳态。默认关闭，可测初次经过的代价。当前速度上限为两倍，稳定期目标为 120 帧且最多占预热的四分之一。时间不足时控制器延长预热并写日志。实际 `warmupFrames` 与 `warmupLap` 保存在 `benchmark.json`。

### 资源包

`options.txt` 中从低到高依次为 `vanilla`、加载器内置资源（Fabric 的 `fabric` 或 Forge、NeoForge 的 `mod_resources`）、各世界配置的 `file/` 包、可选美术包。内置资源包含 LabPBR 基础材质，执行器无需另装基础包。旧素材声明 `rtx-remix` 却没有对应文件夹或 ZIP 时会移除该项，并向标准错误流发出警告，`doctor --json` 的标准输出仍可解析。

- `--resource-pack none` 只关闭美术包，保留世界包。`--resource-pack "local:<pack-path>"` 选择本地包。相对路径从仓库根目录解析。
- `resourcePack.mode` 可为 `none`、`local` 或 `pinned`。本地包用 `localPath`，发布包用 `name`、`version` 及可选的 `package`。下载还需在 `packman/config.packman.xml` 声明 `remote`。文件夹部署名由 `stageName` 决定，缺省为 `rtx-tools-art`，ZIP 沿用原文件名。
- `resourcepack versions` 只列已固定版本和本地版本。`resourcepack fetch --version <version>` 下载另一版本但不改固定值。`--resource-pack <name>@<version>` 可只用一轮。
- 同一轮对照实验要保证文件内容相同。比较 `tools/assets/resourcepacks/<name>_<version>/` 的内容哈希时排除 `.packman.sha1` 和安装标记。`doctor` 只警告缺少的包。

## 相机路径

完整命令、格式和存储规则见[相机路径](../../docs/CAMERA_PATHS.zh-CN.md)。

```text
/rtx benchmark            /rtx camera record <name>
/rtx benchmark status     /rtx camera play <name> [time|fixed-60]
/rtx benchmark stop       /rtx camera seek <seconds>
                          /rtx camera pause | resume | stop | status
```

`record` 让普通 `R` 键进入待命。关闭界面后按一次开始，飞完路线再按一次保存。录制时用 `=`、`-` 每次调整 10 tick，按住 Ctrl 调整 250 tick。小键盘加减键留给原生调试功能。播放、暂停、待命和录制都与基准测试互斥。单独使用 `/rtx benchmark` 会选择最近加载或录制的相机，找不到才使用 `world launch` 指定的相机。

受管理的世界会同时写入 `<gameDir>/camera-paths/<fixture-directory>/` 和素材的 `cameras/`。`cameraStorageKey` 含版本后缀，避免不同版本路径冲突。`cameraCanonicalDirectory` 指定素材目录。缺少定位信息或写入失败时保留游戏副本，失败会在游戏里提示。

### 基准如何采样

默认预热时停在起点。测量帧 i 的路径时间为 `round(i * 1000 / 60)` 毫秒，最多取路径总时长。省略 `recordFrames` 时测量 `max(60, ceil(durationMs * 60 / 1000) + 1)` 帧，包含首尾姿态，短路径在终点等待。手动指定帧数可能截断路线或延长终点停留。交互播放参数为 `fixed-60`，基准结果标记为 `fixed-60hz`，后者独立按帧索引采样。

## 结果文件

游戏把原始数据写到 `<gameDir>/benchmark/results/`，执行器收集到 `tools/results/<timestamp>/run_N/`。

| 文件 | 内容 |
|---|---|
| `benchmark.json` | 仅测量阶段的纳秒耗时 `perFrame`、`perFrameSections`，计数器 `perFrameCounters`、汇总、相机和计时信息 |
| `profile.jfr` | Java Flight Recorder 记录 |
| `profile.tracy`、`profile.csv`、`profile.tracy.*.log` | Tracy 记录、导出与诊断，仅启用时生成 |
| `profile-data.json` | 规范化的单轮性能数据 |
| `runClient.log` | Prism 输出，本轮的 `latest.log`、`remix-dxvk.log`、客户端崩溃报告和 `hs_err_pid*.log` |
| `failure.txt`、`failure.json` | 故障分类、NTSTATUS、最终状态、退出码、转储链接和最多 80 行或 16000 字符的 `logTail` |
| `crash/` | Windows 错误报告转储，与 JNI 桥的崩溃目录分开 |
| `diagnostics/` | 放弃等待时的进程树、桌面截图与 jcmd 快照 |
| `diagnostics-preview/` | 停滞中途的预览，含两份线程转储，不含 JFR。恢复后仍保留 |
| `frame_*.png` | 测量过程中游戏帧缓冲截图 |

上一级的 `manifest.json` 保存 Git、SDK、机器、配置、启动器、标签、结果和文件链接，`aggregate.json` 汇总多轮数据。`launcher` 为 `prism`。`machine.selectedGpu.DriverVersion` 是 WMI 格式，`machine.benchmarkGpu.GL_VERSION` 来自客户端。多显卡机器还应检查实际 OpenGL 渲染器和 `machine.gpus` 列表。

客户端可能在写出有效结果后退出时崩溃，`outcome.status` 仍为 `passed`。耐久测试要检查 `outcome.postCompletionFailures`、`run_N/failure.json` 和转储。失败后本地默认停止，`--ci` 默认继续，可用 `continueAfterRunFailure` 或 `BENCHMARK_CONTINUE_AFTER_RUN_FAILURE` 覆盖。未完成全部指定测量时，最终命令仍会失败。

## 比较结果

```batch
tools\rtx.bat list
tools\rtx.bat compare 20260501_103000 20260501_111500
tools\rtx.bat open --a 20260501_103000 --b 20260501_111500
```

`tools/results/index.html` 和 `catalog.js` 可本地打开。`compare` 只打印核心指标，`show` 和面板显示区段汇总，全部区段见 `aggregate.json` 的 `frame.sections`、`benchmark.json` 的 `summary.sections` 和客户端末尾的 `Sections:` 日志。工具不自动保证工作负载相同。除待测变量外，保持代码基线、素材版本、相机和资源包内容、场景设置、预设、预热策略、SDK 版本和变体、驱动及机器状态一致。

### 场景完整性

比较 `frame.counters.<name>.avg` 中的 `Chunk.Sections`、`Chunk.RetainedPages`、`Chunk.CaptureQueue`、`Chunk.MissingSections`，它们也会进入清单的 `summary.scene`。少绘制了地形会降低耗时。检查 `Chunk.CaptureBlocked`、`Chunk.CaptureEvicted` 和逐帧变化，队列逼近 `BlockDataQueue` 默认上限 512 且页数减少，可能是渲染线程来不及消费。可用 `rtxremix.blockDataQueue.maxPendingItems` 覆盖上限。恢复缺失地形后要重新测基线。

### 主机与架构

每种架构、主机、驱动及 SDK 变体分别建立基线。不同架构可以交叉检查 A/B 变化方向。注意 `machine.hostname`、`machine.power.activeScheme`、`machine.logicalCores`、`machine.uptimeSeconds`、显卡信息和录制时遥测。可在环境或 `tools/.env` 设 `RTXREMIX_EXPECT_POWER_PLAN` 和 `RTXREMIX_EXPECT_LOGICAL_PROCESSORS` 分别检查电源方案与逻辑处理器数，环境优先。未指定则仅记录，无论如何都不会改变主机设置。

若场景计数稳定，多处无关耗时和 `minMs` 普遍上升、`cvPct` 变大，请先检查后台活动、温度、频率、电源和开机时长。只有 JFR 时查 `jdk.OSInformation`。在同主机重复同一提交，比跨日期比较单个数值更有用。

### 相近数据无法证明的事

一次连续 RTX 漫游无法覆盖反复开关 RTX、重载资产、切换世界或维度、打开设置及退出。受改动影响时请分别测试，包括高视距密集场景。实体选择变化还需达到 `RemixEntityPass.MAX_ENTITIES` 编译期上限。`Ent.Skipped` 非零和 `Entity capture cap (...) reached` 警告能证明触发了屏幕外优先选近处的逻辑。仅看 `Ent.Count` 不够，携带光源和原地捕获另有规则。应使用足够密集的素材，或两组都降低同一常量并标注。删除实体会丢失这项覆盖。

### 基准帧率与游戏帧率

基准默认设置 `rtx.dlfg.enable = false`。计时覆盖 `MinecraftClient.render`，不计插入的生成帧。应同时匹配实际帧生成和 DLSS 设置，同一输出尺寸可能对应不同内部渲染尺寸。可专门用 `RTXREMIX_EXTRA_RTXCONF=rtx.dlfg.enable=True` 做实验，仍需另建基线。

### 读懂帧时间和区段

`MinecraftClientMixin` 记录 `MinecraftClient.render` 的入口与返回，包含 tick、客户端任务、原版渲染、捕获、提交、复制与呈现。区段会相互重叠，有些还包含工作线程时间，不能全部相加。`perFrame` 排除预热。查日志 `World loaded, starting warmup`、`Holding warmup`、`Warmup complete` 了解前置时间。p99.9、超过中位数两倍或三倍的次数需按轮分析，注明是否跨轮合计。

- `Entities` 覆盖 `RemixEntityPass.finishFrame`，原版循环内捕获另计。`Ent.Capture`、`Ent.Submit`、`Ent.OffSweep` 为同级注入项，单项可能大于 `Entities`。
- 帧区段 `Particles` 是渲染线程发布和等待，Tracy/JFR 同名区段是粒子线程准备。`Cloud.Gen` 也是工作线程生成时间。
- `Submit` 包含 `submitFrame`，复制和呈现在其他位置。JFR 无法拆开该调用里的原生执行和等待。比较前核对两版 `RemixRenderer` 和 `ChunkManager` 中的计时位置。

`agg_frame` 汇总有效轮次，记录 `runsAggregated` 和 `excludedRuns`。全异常时回退到全部并标记 `allRunsDegenerate`。Tracy 仅对包含对应区段的轮次求均值。`tracy.health.valid=false` 时空区段表示采集有问题。

### 截图

逐一核对所有参考轮次中相同帧序号的地形、光照、材质、实体和第一人称元素。使用同一个 Prism 账号以匹配手臂皮肤。只出现在前几帧的差异要检查异步皮肤和材质下载，再在同一主机和会话复测旧版。

## 着色器编译保护

首次使用某一 SDK 构建时，异步编译期间可能出现没有实际渲染的节流帧。每次测量单独创建 `benchmark/benchmark-rtx-*.conf`，将 `rtx.initializer.asyncShaderFinalizing` 和 `rtx.shader.enableAsyncCompilation` 设为 `false`，通过 `DXVK_RTX_CONFIG_FILE` 先加载 `rtx.conf` 再加载临时配置，进程结束后删除临时文件。子进程还强制 `RTX_ENABLE_ASYNC_COMPILATION=false`。若优先级更高的 `user.conf` 将任一项设为其他值，启动前会报错。

交互启动和手动 `/rtx benchmark` 未启用这项保护。启动需等运行时预热完成，之后的新管线仍可能阻塞某一帧。`warmup-start` 在首个世界帧之前写出，帧 0 停滞已属于心跳超时。先采集现场再考虑调整时限。

- `runner.degenerate_frame_report` 当前拒绝超过 1% 帧低于 3.5 毫秒的记录。游戏中 `maxFps=260` 表示不限帧。
- 有健康轮次时，汇总排除出现超过 5000 毫秒单帧的轮次。仍应查看这些轮次的停滞原因。

## NRC 与稀疏渲染

预设请求某项功能后，还要检查 `runClient.log` 和 `<gameDir>/rtx-remix/logs/remix-dxvk.log` 中的 `Failed to create NRC context`、`Context successfully initialized` 和实际间接光积分器。`nrc_session_log.txt` 会在下次 CLI 启动时移走。DLSS 或光线重建成功不代表 NRC 已初始化。按日志中的库版本核对驱动要求。

稀疏渲染前提以匹配 SDK 的 `rtx_sparse_rendering.cpp`、`rtx_nrc_context.cpp` 和预设实现为准。部分版本要求同时启用 DLSS 光线重建和 NRC，其他版本可以使用不同积分器。出现 `Neural Radiance Cache is disabled; sparse rendering will not run` 时记录实际回退状态，更换积分器需要重新测基线。

## 停滞监控

| 配置键 | 触发条件 | 当前秒数 | 到期行为 |
|---|---|---:|---|
| `profiling.benchmarkStartupStallSeconds` | 未见状态且启动日志停止增长 | 480 | `StartupHang` |
| `profiling.benchmarkStallPreviewSeconds` | 进度特征未变化 | 45 | 仅采集预览 |
| `profiling.benchmarkHeartbeatStallSeconds` | 进度特征未变化 | 90 | `Stalled:<status>` 并终止 |
| `pollTimeoutSeconds` | 从启动算起，不论进度 | 600 | `Timeout` 并终止 |

依次用 `BENCHMARK_STARTUP_STALL_SECONDS`、`BENCHMARK_STALL_PREVIEW_SECONDS`、`BENCHMARK_HEARTBEAT_STALL_SECONDS`、`BENCHMARK_POLL_TIMEOUT_SECONDS` 覆盖。将预览设为 0 可关闭预览，总时限仍生效。上述计时从 Prism 启动游戏 JVM 后开始。此前等待 JVM 的上限使用启动时限，工作树第一次运行目标版本或启动时限为 0 时至少等十分钟，Prism 提前退出则尽早报告。若游戏在发现 JVM 之前已退出，仍会检查其崩溃报告。

进度特征忽略心跳 `sequence`。状态来自世界渲染的 `onFrameEnd`，活着但未渲染世界帧的客户端也会看似停滞。每次冻结只采一次预览，省略耗时的 JFR。排查时依次查看以下证据。

1. 对比 `diagnostics-preview/java-*.threads.txt` 与 `.threads-2.txt` 中渲染线程的 `cpu=`、`elapsed=`。长时间内 CPU 消耗低说明在等待。
2. 看 `diagnostics/failure.json` 的 `logTail` 和 `failure.json` 的 `benchmarkStatus`，核对状态、阶段、帧和地形计数器。
3. 对照相同配置的正常轮次，从 `Auto-trigger starting` 查到 `Holding warmup`，先确定同一提交的失败率。

设备丢失可能使渲染线程停在 `RemixBridge.submit`。日志出现 `VK_ERROR_DEVICE_LOST` 时优先分类为 `DeviceLost`，否则可能只报 `Stalled`。

## 原生崩溃

`runner.classify_run_failure` 优先查日志中的 NTSTATUS，其次看游戏进程退出码是否落在 `0xC0000000` 到 `0xCFFFFFFF`。Minecraft 的 -1、-2 不属于此范围。`0xC0000005` 表示 `AccessViolation`，`0xC0000374` 表示 `NativeHeapCorruption`，其余如 `0xC0000409` 记为 `NativeCrash:<code>`。没有 NTSTATUS 时，JVM 致命日志、游戏崩溃报告和设备丢失日志可分别得到 `JvmCrash`、`MinecraftCrash`、`DeviceLost`。分类只标明证据。

- `run_N/crash/` 收集 Windows 错误报告的 LocalDumps。`BENCHMARK_CRASH_DUMP_DIR` 可覆盖默认的 `C:\CrashDumps`，`BENCHMARK_CRASH_DUMP_WAIT_SECONDS` 控制等待时长。只有发现原生终止迹象才会等待。
- `<gameDir>/crash/minidump_*.dmp` 和 `crash_report_*.txt` 由 JNI 桥写入，不自动复制到 Windows 转储目录。
- `hs_err_pid*.log` 来自 JVM。快速失败可能没有 JVM 或原生桥报告，请核对 PID 和 Windows 应用程序事件日志。
- 对仍在等待的客户端，按[启动器指南](LAUNCHER.zh-CN.md)确认 PID 后执行 `tools\rtx.bat diag hang --pid N`，在 `<gameDir>/hang-dumps/` 保存 Java 栈和完整原生转储。**转储可能含登录会话，切勿公开分享。**

先确定故障模块、操作、运行时和驱动。OpenGL 驱动中出现 `TextureOverlay.renderTextureOverlay` 只说明当时的绘制操作，NRC 初始化后的堆异常也要进一步定位。设备丢失需 GPU 故障证据。若选用的运行时支持 Aftermath，可在专门复现前于游戏目录 `dxvk.conf` 设置 `dxvk.enableAftermath = true`，保存故障输出。探针可能影响性能，请与正常 A/B 测量分开。

## 深入分析

大多数 `ProfileScope` 同时产生 Tracy 区段和 JFR 的 `minecraft.JavaPhase`。与已有 Tracy 区段交叠的原版渲染跨度只产生 JFR 阶段和 Tracy 曲线。

执行器使用上游 Tracy v0.8 Windows 工具，协议版本 55。`tools/tracy-tools/capture/capture.exe` 采集，`tools/tracy-tools/csvexport/csvexport.exe` 导出。下载时 PATH 需含 `tar.exe`，ARM64 通过模拟运行 x86_64 工具。用 `tools\rtx.bat sdk local --path <runtime-dir>` 部署支持 Tracy 的本地运行时，或从 `sdk.tracyRemote` 获取固定版本配套的 `-debugoptimized` 构建。下载失败会保留旧 SDK，也不会覆盖本地来源。

在 `tools/` 下分析原始记录。

```batch
uv run python -m rtx_tools.profiler.jfr_phase_summary results\<timestamp>\run_1\profile.jfr -t "^Render thread$|^main$"
uv run python -m rtx_tools.profiler.jfr_phase_hotspots results\<timestamp>\run_1\profile.jfr --phase "Chunk.Gen"
```

[性能分析](PROFILING.zh-CN.md)介绍手动 JFR 导出、Tracy 兼容性和采集质量、原生等待、进程 CPU 与内存计数器。规范化数据格式见 [profile-schema.json](../src/rtx_tools/profiler/profile-schema.json)。
