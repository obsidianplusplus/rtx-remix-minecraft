# 开发启动面板

[English](LAUNCHER.md) · **简体中文**

`tools\rtx.bat` 或 `tools\rtx.bat menu` 打开 `rtx_tools.launcher` 的终端界面。面板收集启动和测试选项，调用已有 CLI 处理下载、暂存、构建与启动。排错时先看 CLI 和构建输出。首次设置见[开发工具](../README.zh-CN.md#首次运行)。

## 交互模式

```batch
tools\rtx.bat
```

方向键移动，Enter 选择，Esc 返回，Ctrl+C 或输入结束会恢复控制台并正常退出。面板同时显示世界、美术包、加载器、启动器、质量档、SDK 变体、来源及自动刷新状态。

**Launcher** 显示 Prism 账号或未安装、未登录等原因。选择该行会运行 `prism signin`。在 Accounts、Manage Accounts、Add Microsoft 中登录拥有游戏的账号并关闭 Prism。游戏使用该档案身份，见[登录说明](../../docs/GETTING_STARTED.zh-CN.md#登录-prism)。

**World** 与 **Art pack** 默认打开。关闭世界会进入主菜单。美术包开启时使用合并配置的 `resourcePack.mode`，`pinned` 使用锁定版本，`local` 使用 `localPath`，`none` 不启用。关闭时显式传入 `--resource-pack none`，世界资源包仍高于模组内置材质。

首次选择 **Launch game** 会获取已锁定的世界和美术包。配置中的美术包下载失败时，交互启动提示 `tools\rtx.bat resourcepack fetch` 后继续。显式版本包、基准和 `screenshots refresh` 遇到失败会停止。清空世界锁定值或配置禁用美术包时，面板会显示原因，启动时再次提醒。默认 **Custom** 保留游戏内设置。

面板不选具体世界名、资产版本或本地包目录，这些用 CLI 明确传入。相机和运行次数在 **Run benchmark** 中选，基准要求启用已配置的世界。面板使用 Windows 标准控制台输入和 VT 输出，支持 Windows Terminal 和 Windows 10 以上控制台。重定向输入时用 `--mode`。选择保存在忽略的 `tools/.launcher-state.json`。从 `tools/` 执行 `uv run rtx` 也能打开面板。

## 非交互模式

用 `--mode` 跳过面板，否则使用已保存的交互选择。`--dry-run` 可预览实际命令。指定模式时直接打印退出，交互时选操作后预览，不保存状态或变更 SDK。

| 选项 | 值和效果 |
| --- | --- |
| `--mode` | `menu` 进入主菜单，`play` 启动指定世界，`benchmark` 运行基准 |
| `--minecraft-version` | [清单](../../project-state.json)中的目标，缺省使用环境设置或清单默认值 |
| `--loader` | 目标提供的加载器 ID，缺省使用环境或合并配置 |
| `--sdk` | `release` 或 `tracy`，转交 `--sdk-variant`，默认 release |
| `--world` | 世界名或忽略大小写的 `none`。后者进入主菜单，基准不接受 |
| `--resource-pack` | `none`、`local:<path>`、`<name>@<version>`、`pinned`，本地相对路径基于仓库根 |
| `--camera` | 基准路线名称 |
| `--preset` | `low`、`medium`、`high`、`ultra`、`Custom`。省略沿用合并值，Custom 不覆盖 |
| `--runs` | 正整数，省略或非法时保留运行器默认值 |
| `--dry-run` | 只显示最终命令 |

`menu` 对应 `launch`，`play` 对应 `launch --world ...`，`benchmark` 对应 `run` 并传入所选世界和相机。

```batch
tools\rtx.bat menu --minecraft-version 1.21.1 --mode play --loader forge --sdk release --world MyWorld --resource-pack none
tools\rtx.bat menu --minecraft-version 1.21.1 --mode benchmark --loader neoforge --sdk tracy --world MyWorld --camera benchmark --resource-pack none --dry-run
```

也可直接给 `launch`、`run` 传版本和加载器。切换只修改该检出的 Prism 实例，保留官方目录和无关实例。Fabric 仅用 Loader，现存 Fabric API 保留。Forge 安装新 JarJar，NeoForge 安装普通模块 JAR。`JAVA_HOME` 保持 JDK 21，`JAVA25_HOME` 指向含 `bin\javaw.exe` 的 Java 25。质量预设不会替换 `render.modSettings` 的场景设置。

## SDK 变体与来源

`release` 和 `tracy` 表示需要的变体，Packman 与本地 dxvk 构建表示来源。`remix-runtime/<arch>/` 中带 `.local-sdk-source` 的副本对两种请求都生效。Tracy 要求 `runner.sdk_has_tracy` 在 `d3d9.dll` 或旁边的 `usdg.dll` 中找到插桩符号。检测失败不会下载覆盖本地来源。选择 release 也不会移除本地 DLL 的插桩。对比两组结果时必须核对真实版本和插桩状态。

`runner.fetch_sdk` 在 `run`、`launch`、`world launch` 前检查本地副本，默认刷新变化的 DLL。面板提示 `local (refresh available)` 时也可手动更新。源还在编译时可暂时关闭自动更新。

```batch
tools\rtx.bat sdk auto-restage off
tools\rtx.bat sdk restage
tools\rtx.bat sdk auto-restage on
```

`sdk auto-restage` 不带参数时显示当前值。修改仅写入 `tools/config.local.json` 的 `sdk.autoRestage`。关闭自动刷新或源目录消失时会保留快照并告警。没有单次启动禁用开关。普通 Gradle 不执行 Python 的新鲜度检查。恢复锁定版本见 [SDK 来源](../README.zh-CN.md#sdk-来源)。

## 配置

依次合并 `tools/config.json`、基准默认值、本地配置、所选测试场景与显式参数。世界配置无法替换显式质量档或资源包。可变锁定和自动刷新只写入本地文件。`world.remote`、`resourcePack.remote` 使用 `packman/config.packman.xml` 所配置的远程源。版本列表只报告本地和配置项；本地素材、匹配的本地 SDK 与工具测试均无需素材服务。

## 开发客户端

安装版 Prism 按检出目录名与路径哈希创建实例，共用登录。便携版使用 `run-prism/instances/rtx-remix-dev/.minecraft`。同一安装版可执行文件一次服务一次启动。不同便携版可以并排运行工作树，但同一检出只允许一个客户端，避免共写 `logs/latest.log`、`rtx-remix/logs/remix-dxvk.log`、`session.lock` 并争抢 GPU。

`run`、`launch` 和 `world launch` 在写文件前检查已运行的客户端及所选 Prism。启动命令即使失败也可能留下进程。检查 `benchmark/runner.py` 的 `find_checkout_java_processes` 和 `GRADLE_HELPER_MARKERS`。完整命令行中的实例、`.gradle/`、`build/`、`run/` 路径用于区分客户端及嵌套工作树。选定 Prism 未关闭时请先退出，避免已有进程接管后丢失参数。

用可执行路径和完整命令行确认归属，再记录 PID。Gradle 包装器、守护进程、工作进程和启动器也可能包含仓库路径。只操作已确认属于自己的客户端。快速退出且未生成崩溃报告时可按 PID 查 Windows 应用程序事件日志。

**不要在其他 Java 任务运行时执行基准测试。** 基准运行器会在启动和清理阶段结束全机的 `java.exe`、`javaw.exe`、`capture.exe`。跳过客户端预检不能停用这项清理。交互式 `launch` 和 `world launch` 不做这项清理。共享机器可改用[手动采集](PROFILING.zh-CN.md#并存客户端时手动采集)，但仍要考虑 CPU、GPU 竞争。

失焦后使用 `framerate.unfocused`，当前默认 10 FPS，由 `UnfocusedFramerateLimit` 控制。可在后台帧率设置或 `render.modSettings` 覆盖。工具每次写入 `pauseOnLostFocus:false`。基准应保持前台焦点。

自动输入要发给已核实 PID 的窗口，避免全局按键。`WM_KEYDOWN`、`WM_CHAR`、`WM_KEYUP` 也要求游戏处于可接收输入的状态。检查 `latest.log` 的 `[CHAT]` 反馈，启动新 JVM 前先保存旧日志。`diag hang` 在 PID 消失时会回退选择，`diag focus-torture` 依赖标题，二者都不能用作进程归属证明。

## 工作树

运行目标工作树自己的 `tools\rtx.bat`。SDK、结果、测试素材锁定及专属实例均归该检出。便携账号需单独登录。SDK 可用 `--path` 消除相邻路径假设。Git 不带忽略的素材，需要复制完整目录、导入或获取具体版本。Tracy 工具单独下载。锁定文件变化后明确执行 `sdk packman`，再通过 `sdk status` 确认。

## 运行时遥测

遥测由原生运行时管理。开发或基准启动也可能发送数据。具体行为应核对对应版本的 `src/util/util_sentry.cpp`、`util_sentry.h`、`util_local_data.cpp` 和 `src/dxvk/imgui/dxvk_imgui_first_use_guide.cpp`。是否编入 Sentry、用户同意与运行时传输逻辑共同决定行为。

支持 `RTX_SENTRY_TEST_DSN` 的构建可将传输指向测试端点。不可达时会在 `rtx-remix/logs/.sentry-native` 缓存待发数据，既不删除也不重置许可。测试变量只在启动进程中设置，不要永久写入用户或系统环境。启动器没有自动关闭遥测的机制。

`RTX_AUTOMATION_DISABLE_BLOCKING_DIALOG_BOXES=1` 在相关集成中还会启用自动化同意。支持该配置的运行时可用 `rtx.automation.disableBlockingDialogBoxes = True` 隐藏界面而不设置上述环境模式。无人值守前先验证实际版本。应用与环境标签由运行时决定。

更多命令和测试流程见[基准测试](BENCHMARKING.zh-CN.md)。
