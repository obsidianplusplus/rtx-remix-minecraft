# 开发工具

[English](README.md) · **简体中文**

本目录负责开发启动、世界与资源包、基准测试、性能分析和 SDK 暂存。构建已安装的模组无需 Python 工具。以下从仓库根目录运行，首次构建前参阅[开发入门](../docs/GETTING_STARTED.zh-CN.md)。

## 参与工具开发

行为以 `src/rtx_tools/`、根配置和 Java 采集代码为准。提改动前阅读[贡献准则](../CONTRIBUTING.zh-CN.md)与 [tools/AGENTS.md](AGENTS.md)。源码或测试改动后用锁定环境执行 `tools\rtx.bat check`，提交前再执行 `tools\rtx.bat check --tests`。

## 首次运行

准备 JDK 21、Java 25、C++ 工具链以及 Prism Launcher 9.0 或更新版本。`JAVA_HOME` 指向编译用 JDK 21，`JAVA25_HOME` 指向游戏架构的 Java 25。构建 1.20.1 Forge 时另设 `JDK17_HOME` 指向 JDK 17。开发工具使用已安装的 Prism 或现有便携版，不下载启动器。

```batch
tools\rtx.bat prism signin
```

登录拥有 Minecraft Java 版的 Microsoft 账号后关闭 Prism。安装版复用原有账号并为每份检出创建独立实例，便携版将账号配置和实例放到 `run-prism/`。不要复制或上传 `accounts.json`。多账号可按下文设置 `prism.account`。

```batch
tools\rtx.bat
```

无参数或 `menu` 打开[开发面板](docs/LAUNCHER.zh-CN.md)。确认版本、加载器、世界、材质包、画质、SDK 变体和来源，再启动。默认启用已锁定的演示世界与美术包，不强制画质档。首次使用会下载游戏、依赖、世界和材质。若只想进主菜单，可执行 `tools\rtx.bat launch`。选择不同目标时用 `--minecraft-version` 和 `--loader`，可用组合以[版本清单](../project-state.json)为准。

工具写入专属实例，更新匹配的游戏和加载器组件、模组与运行时。Fabric 只需 Loader，Forge 用本次构建的 JarJar，NeoForge 用对应模块 JAR。不会改写日常游戏目录。首次加载时等待异步着色器编译和地形流送。输入 `/rtx status` 核对「渲染器：已初始化」「SDK：可用」。地形加载后，已加载区块数和常驻地形页数应大于零。这些计数不代表着色器已经就绪。Alt+X 可在游戏或任意游戏界面上打开原生菜单。

## 常用命令

```batch
tools\rtx.bat prism signin
tools\rtx.bat doctor
tools\rtx.bat sdk status
tools\rtx.bat versions
tools\rtx.bat target-status --minecraft-version 1.21.1
tools\rtx.bat run --runs 1
tools\rtx.bat run --world MyWorld --camera benchmark --resource-pack none
tools\rtx.bat open
tools\rtx.bat check
```

第一条 `run` 测试演示世界自带的 `benchmark` 路线。第二条使用自己导入的世界和录制的路线。**基准测试有整机进程清理行为**，共享机器先读[客户端管理](docs/LAUNCHER.zh-CN.md#开发客户端)，不要在其他 Java 任务运行时执行。

| 命令 | 行为 |
| --- | --- |
| `prism signin` | 打开选定的 Prism 账号配置 |
| `doctor [--loader <id>]` | 只读检查基准准备情况，包括加载器、世界、版本 1 相机、Java、启动器与账号、SDK。指定 `--sdk-variant tracy` 时检查对应运行时和采集工具 |
| `versions`、`target-status` | 查看版本清单或选定目标的构建、产物与运行证据 |
| `check` | Ruff 格式和静态检查、ty 类型检查。`--tests` 增加完整 pytest 和公开边界，`--no-types` 明确跳过类型检查 |
| `open` | 打开结果面板 |
| `diag hang --pid N` | 采集 Java 线程栈和完整原生转储，保留进程 |
| `diag focus-torture` | 循环切换焦点，每五轮最小化与恢复一次。默认 80 轮，每状态 3 秒，可设 `--max-cycles`、`--dwell-seconds` |

挂起诊断将 `jstack.txt` 和 `native.dmp` 写到游戏目录 `hang-dumps/<yyyyMMdd_HHmmss>/`。目标 Java 同目录需有 `jstack.exe`。原生转储包含会话内存，**不要公开上传**。指定 PID 消失后会回退到 Minecraft 窗口或占用最大的 Java 进程，务必先核实完整命令行。焦点测试按标题选窗口，只应在唯一客户端存在时使用，挂起后先暂停并抓原生转储，再恢复抓 Java 栈。两条诊断命令均支持 `--print-output-root`，只打印路径，不接触进程。

## 区分三种工作流

| 目标 | 入口 | 影响位置 |
| --- | --- | --- |
| 迭代、演示或试验本地运行时 | `tools\rtx.bat` 或 `launch` | 当前检出专属 Prism 实例 |
| 手动部署已有开发构建 | `tools\rtx.bat install --minecraft-version <version> --loader <id>` | 默认 `%APPDATA%\.minecraft`，可指定 `--game-dir DIR` |
| 使用发行安装包 | 解压后执行 `install.bat` | 向导选择的实例或配置 |

`install` 不会构建、启动游戏或管理加载器。选择顺序为命令行、`RTXREMIX_MOD_LOADER`、合并配置、清单默认值。它复制匹配的开发 JAR、运行时、JNI 桥、场景配置和纹理，运行 `packaging/migrate_resource_packs.ps1` 清理识别出的旧 `rtx-remix-labpbr`，保留用户资源包顺序，在下方安排原版及对应内置包。迁移失败则安装失败。架构可用 `--arch win64`、`--arch arm64` 或 `REMIX_ARCH` 指定，`REMIX_BUILD` 指向自定义运行时，`REMIX_FORCE_SDK_COPY=1` 强制重新复制。相对路径从仓库根目录解析。

## Python 环境与发布前检查

工具使用一个 uv 项目，要求 Python 3.15 及以上、uv 0.13 及以上。首次使用 `rtx.bat` 可为当前用户安装缺少的 uv，已有旧版本可用 `uv self update`。所有工具共用 `tools/.venv/` 和受版本控制的 `uv.lock`。进入 `tools/` 后也可直接执行以下命令。

```batch
uv sync
uv run rtx --help
uv run python -m rtx_tools --help
uv run python -m rtx_tools.profiler.jfr_summary <capture.jfr>
```

JSON、Python 和 JFR 结构化数据使用 UTF-8。Windows 原生控制台使用控制台代码页，重定向的 JVM 和 Packman 文本使用系统编码。只对信息性诊断使用替换解码。

发布前设置 `PUBLIC_COMMIT_RANGE=main..HEAD` 再执行 `tools\rtx.bat check --tests`，也会扫描新增提交信息。公开规则扫描除检查模块本身以外的全部受跟踪文件，标准签署与评审尾注除外。[构建流程](../.github/workflows/build.yml)按清单验证目标，GPU 基准需要本地运行。依赖新运行时 API 的改动须等实现包发布，顺序见[跨层更新约定](../AGENTS.md#runtime-and-java-api-changes)。

## 首次启动排查

- Prism 打开后停止时，检查账号所有权和 `prism.account`，登录后关闭 Prism 再试。首次启动游戏窗口出现前可能在下载资源。
- 找不到地图时先导入或选择已暂存的存档。只有基础材质时检查 **Art pack** 及版本。关闭该开关会省略附加美术包。
- Alt+X 无反应时用左 Alt，AltGr 会同时发出 Ctrl。查 `/rtx status` 和专属实例 `logs\latest.log` 中的 `RTX Remix renderer initialized successfully!` 或相邻错误，再运行 `sdk status`。
- 新 DLL 没有效果时执行 `sdk restage`。加入后退出码为 `-1073741819` 时先保存日志，再排查旧 `javaw.dxvk-cache`。工具启动前将它放入 `run-state-aside\`，仅凭退出码不能断定缓存有问题。
- `VK_ERROR_DEVICE_LOST` 是原生设备故障，客户端可能仍存活。先保留证据。GPU 空闲且挂起时可用 `diag hang --pid N`。详见[原生崩溃](docs/BENCHMARKING.zh-CN.md#原生崩溃)。
- `[RTX Opacity Micromap] Out of memory budget` 可能每次会话只报告一次。除了驻留场景大小，还应看网格创建和更替。默认 [rtx.conf](../packaging/rtx.conf) 关闭此功能，先确认生效值和运行时版本。
- 驱动程序的按程序设置要指向真正运行游戏的 `javaw.exe`，同时记录路径和驱动版本。

## SDK 来源

区分变体 `release`、`tracy` 和来源 Packman、本地副本。先用状态命令查看，按需选择其余命令，最后一条会恢复锁定的 Packman 包。

```batch
tools\rtx.bat sdk status
tools\rtx.bat sdk local
tools\rtx.bat sdk restage
tools\rtx.bat sdk packman
```

`sdk local` 支持 `--arch` 和 `--path`，默认先找记录的来源，再找本地配置，最后查相邻仓库 `../dxvk-remix/_output`。

```json
{
    "sdk": {
        "localPath": "../my-runtime/_output"
    }
}
```

本地来源复制到 `remix-runtime/<arch>/` 并写 `.local-sdk-source`。重编译不会自动改变已暂存的副本。`run`、`launch` 和 `world launch` 默认检查变化并刷新，普通 Gradle 不做新鲜度检查。源仍在编译时可用 `sdk auto-restage off`，当前副本会保留并给出提示。`sdk auto-restage on` 恢复，设置只写入本地文件。Tracy 需求必须由实际 DLL 满足，修改标签不能移除或生成插桩。

## 配置

同名项按以下顺序深度合并，后者优先。

1. `tools/config.json`。
2. `tools/src/rtx_tools/benchmark/config.json`。
3. 忽略的 `tools/config.local.json`。
4. 所选世界的 `config.json`，不接收其 `world` 键。
5. 显式 CLI 选项，包括资源包和预设。

更换世界名称时不继承旧的 `version`、`camera`、`package`。更换美术包时清除旧版本与包名。其余 `remote`、`mode`、`stageName` 等仍合并。准备运行时还会读取环境覆盖，可用 `run --dry-run` 查看结果。

```json
{
    "prism": {
        "executable": "<path to prismlauncher.exe>",
        "account": "<profile name>"
    },
    "launch": {
        "jvmArgs": ["-Drtxremix.logVisibleSet=true"]
    }
}
```

`launch.jvmArgs` 影响每次启动，包括基准。试验后应清理。详见[登录](../docs/GETTING_STARTED.zh-CN.md#登录-prism)和 [JVM 参数](../docs/TUNING.zh-CN.md#jvm-参数)。

世界、美术包和 Tracy 运行时分别使用 `world.remote`、`resourcePack.remote`、`sdk.tracyRemote`。可用 `world.package` 和 `resourcePack.package` 覆盖推导名称。Packman 共用根目录引导程序和 `packman/config.packman.xml`。`world versions` 与 `resourcepack versions` 只列锁定版本和本地副本。没有锁定时获取需显式给 `--version`，下载不会更改锁定。本地存档和本地资源包无需远程服务。

## 文档和目录

[启动面板](docs/LAUNCHER.zh-CN.md) · [基准测试](docs/BENCHMARKING.zh-CN.md) · [世界与路线](docs/BENCHMARK_FIXTURES.zh-CN.md) · [性能分析](docs/PROFILING.zh-CN.md) · [相机路径](../docs/CAMERA_PATHS.zh-CN.md)

| 路径 | 职责 |
| --- | --- |
| `src/rtx_tools/`、`config.py` | Python 包、入口、配置合并与本地更新 |
| `src/rtx_tools/benchmark/` | 运行器、面板、结果元数据、配置 |
| `src/rtx_tools/profiler/` | JFR、Tracy 分析与 `profile-schema.json` |
| `tests/`、`pyproject.toml`、`uv.lock`、`.venv/` | 统一测试、项目、依赖锁和本地环境 |
| `rtx.bat`、`launcher.py`、`launcher_console.py` | Windows 入口、开发面板 |
| `client.py`、`prism.py`、`prism_launcher.py` | 游戏目录归属、Prism 查找、配置、账号与启动 |
| `config.json`、`config.local.json` | 共享默认值和本机覆盖 |
| `diagnostics.py`、`_diag_win32.py` | 挂起采集和焦点循环 |
| `results/`、`tracy-tools/` | 清单、采集数据、报告和下载的 Tracy 工具，均忽略 |
| `assets/`、`docs/` | 世界与资源包、`shots/` 镜头集，以及技术指南 |

## 增加工具

以脚本位置确定路径。`benchmark/util.py` 中的 `PROJECT_DIR` 为仓库根，`PRISM_DATA_DIR` 为便携账号目录，`RUN_DIR` 为活动游戏目录，`TOOLS_DIR` 与 `ASSETS_DIR` 指向工具和素材。`util.project_path` 解析用户相对路径。诊断输出基于 `util.RUN_DIR`。复用根目录 Packman，保持 Gradle 和已打包模组独立。公开边界测试在 `tests/benchmark/test_public_boundary.py`。
