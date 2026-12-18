# 玩家指南

[English](PLAYING.md) · **简体中文**

这份指南从解压到首次进入世界，也介绍手动安装、联机、隐私和排错。使用安装包不需要开发工具。先看[本版差异](../README.zh-CN.md#本版与-nvidia-官方仓库的区别)和 [Windows 版本表](WINDOWS_ZH.md)。

完整安装包提供 **9 个游戏版本、19 种游戏与加载器组合**。官方启动器、Prism 和手动安装均使用 **Java 25**。26.4.1 的三种加载器均为测试版，请先查看[功能范围](WINDOWS_ZH.md#2641-测试版)，使用独立目录和新测试世界。

## 准备工作

- Windows 10 或 11，x64 或 ARM64，使用与系统架构一致的安装包和 Java 25。拥有 Minecraft Java 版的 Microsoft 账号。
- GeForce RTX 30 系列或更新显卡，NVIDIA 616.92 或更新驱动。推荐系统内存 16 GB。
- 安装过程需要联网，预留约 5 GB 空间，完成后占用约 3 GB。Java、所选加载器和运行时均可由向导准备。Fabric 版不依赖 Fabric API，也不会删除现有的 API 文件。

本项目仍在测试阶段，主要围绕 [BlockWorks](https://www.blockworks.uk/) 制作的展示世界调校。其他维度、生物和游戏情境覆盖较少，渲染或区块加载模组容易冲突。建议从独立实例开始，备份原存档，避免用旧版本打开新世界。参见[已知问题](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues)和[报告问题](#报告问题)。

## 下载与启动器选择

请从[本仓库发布页](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases)获取 Windows 安装包，或按[构建指南](GETTING_STARTED.zh-CN.md)自行打包。完整包可含 RTX Remix Materials 材质包和 RTX Remix Showcase World 展示世界。本地精简包没有这两项，向导不会选中它们。

**Minecraft 官方启动器**　先运行一次目标版本，再关闭游戏和启动器。可复用匹配的安装配置，向导会读取该配置的 `gameDir`。未指定目录时使用 `%APPDATA%\.minecraft`，同目录的配置共用世界、模组和资源包。推荐为每个版本、加载器单独指定目录。

**Prism Launcher**　使用现有 Prism，或由向导下载便携版并创建独立实例。实例里的世界与平常的存档分开。若未检测到已有安装，选择使用已有 Prism，指定包含 `prismlauncher.exe` 的文件夹，后续安装会记住它。两种启动器均需登录拥有游戏的 Microsoft 账号。

## 安装

1. 将整个 ZIP 解压到可写目录。不要从压缩包内直接运行脚本。
2. 使用自己的 Windows 账号双击 `install.bat`。不需要管理员权限，安装器会拒绝以另一管理员账号运行。
3. 选择目标游戏版本，用方向键和回车选安装、升级或修复。若要更换加载器或启动器，选安装。Esc 可取消。
4. 选启动器和 RTX Remix Renderer。若附带材质包或世界，可按需选择。材质包会对共享该目录的配置生效，可在选项的资源包页面停用。已有 `saves\NVIDIA RTX Demo` 会保留。
5. 选择一种有匹配版本的加载器。自动查找 Java 25，或输入 Java 安装目录、`java.exe`、`javaw.exe` 的路径。缺少匹配架构的 Java 时可下载 Eclipse Temurin。
6. 若同时有官方经典版和商店版配置文件，选择实际使用的文件。多个配置匹配时按名称和目录确认。预览游戏版本、加载器、Java、目录和要替换的文件，再按 Y。
7. 打开启动器。便携 Prism 位于 `%LOCALAPPDATA%\RtxRemixMinecraft\PrismLauncher\prismlauncher.exe`。在 Prism 的「账号」中进入「管理账号」，选择添加 Microsoft 账号。
8. 启动完成页列出的配置或实例。复用的官方配置保留原名。进入单人游戏，创建测试世界。若已安装与当前版本兼容的展示世界，也可选择 **NVIDIA RTX Demo**。

### 手动安装

已有模组实例时，先配置 Java 25 和[匹配的加载器](WINDOWS_ZH.md)，再选择同一游戏版本的独立通用 JAR。安装包内的 `components` 组件缺少原生运行时，不能单独放入 `mods`。第三方模型若只实现 Fabric Renderer API，可能无法正确显示。

1. 将独立 JAR 放入实例的 `mods\`。通用包在首次启动时解压本机架构的运行时和纹理。
2. 若有兼容的可选材质包，将 `RTX-Remix-Materials-<version>.zip` 原样放入 `resourcepacks\`，启动游戏并在「选项」「资源包」中启用。
3. 若有兼容的展示世界，将 `RTX-Remix-Showcase-World-<version>.zip` 解压到 `saves\`。确保路径为 `saves\NVIDIA RTX Demo`，没有多套一层目录。
4. 26.4.1 可保留启动器的默认 JVM 参数或已有设置。向导为官方启动器安装该版时也会保留这些参数。表中的 1.20.x 和 1.21.x 可选用 2 GB 堆与 G1GC 参数，完整值见[安装脚本](../packaging/installer.ps1)的 `RECOMMENDED_JVM_ARGS`。

手动安装需自行更换 JAR 和资源包，移除时参考[文件清单](../packaging/INSTALL.md#uninstall)，不要依赖向导的升级、修复和卸载记录。

## 首次启动和检查

安装或升级后，解压运行时和编译着色器需要时间。短时间的暗画面或场景不完整可以先观察。1.21.1 的内置基础 PBR 材质可由 RTX Remix Materials 和更高优先级的个人资源包覆盖。26.4.1 读取游戏当前图集和兼容资源包，未内置旧版基础材质。

在聊天栏输入 `/rtx status` 查看中文诊断。执行 `/rtx off` 观察原版画面，再执行 `/rtx on` 重新启用光追。

**26.4.1 测试版**　单行报告以 `RTX Remix 26.4.1` 开头。初始化后会列出区块、地形页、实体绘制次数和含地形的光追帧数。首批地形页就绪前仍会显示原版画面。间隔几秒再次查询，观察含地形的光追帧数是否增长。

Windows 上保持默认图形后端即可使用 OpenGL。手动指定 Vulkan 时游戏保留原版渲染。要恢复光追，请切换到默认或 OpenGL 并重启游戏。若启动器支持自定义游戏参数，也可加入 `--graphicsBackend OPENGL`，请勿填在 JVM 参数栏。初始化失败后需排查原因并重启游戏。

**1.21.1**　正常时能看到「渲染器：已初始化」「SDK：可用」，总开关显示是否启用 RTX。也可按 F8 切换。

### 设置

以下设置和快捷键适用于 1.21.1。26.4.1 测试版使用 `/rtx settings` 打开原生图形设置，Alt+X 切换原生开发者菜单。模组按菜单状态接管并归还键鼠输入。旧版设置页、F8 切换及相机路径命令尚未移植。

标题页或暂停菜单的「选项」中有 RTX Remix 设置，可调整距离、帧率、天空、照明和材质。画质档由其中的 RTX Remix 图形设置按钮打开原生菜单。Alt+X 打开开发者菜单。两者都有自己的保存与覆盖规则，见[设置详解](SETTINGS.zh-CN.md)。

原生菜单和首次使用指南打开时会接管所有键鼠输入，包括 Esc。用菜单的关闭按钮或 Alt+X 退出。若不希望每次启动都看到首次使用指南，选择 **Never Show This Again**。

## 多人游戏

26.4.1 测试版的四条命令在本机处理，尚未注册铜信标，也没有区域编辑命令。以下例子适用于 1.21.1。

路径追踪和 `/rtx` 命令主要影响本机画面。铜信标是真实方块，服务器也需安装模组才能放置。单人世界保存 `/rtx zone` 定义的区域，多人模式只作用于本次客户端会话。单人游戏用于稳定帧时间的区块发送节流不适用于远端服务器。多人模式测试较少。

## 崩溃报告与隐私

模组自身不收集数据。附带的 RTX Remix 原生运行时首次使用指南有两项默认勾选的权限。

- **基本会话和系统信息**　每次启动可提交模组、游戏、加载器、Remix 的版本和构建信息，以及 GPU、驱动、Windows 版本、内存和会话配置。
- **技术崩溃信息**　发生崩溃时可提交上述系统信息、崩溃类型、GPU 诊断状态、进程内存快照和 `remix-dxvk.log`。

直接关闭向导会保留当前勾选状态。可取消任意一项，支持原生图形设置菜单的版本也可在 **Permissions** 页修改。待提交数据保存在游戏目录 `rtx-remix\logs\.sentry-native\`，成功上传后删除。关闭技术崩溃信息后仍会在本地记录，下次启动询问是否发送，拒绝则删除。详见 [NVIDIA 隐私政策](https://www.nvidia.com/en-us/about-nvidia/privacy-policy/)与[运行时崩溃报告文档](https://github.com/NVIDIAGameWorks/dxvk-remix/blob/main/documentation/SentryCrashReporting.md)。

## 故障排查

| 现象 | 建议 |
| --- | --- |
| 初入世界画面暗、建筑不完整，或启动前像卡死 | 首次解压和编译着色器需要时间。持续不恢复再查日志 |
| 26.4.1 使用 `/rtx on` 后仍显示原版画面 | 查看 `/rtx status` 的后端与初始化诊断。恢复 OpenGL 后重启并查阅 `logs\latest.log`。若已初始化，观察地形页数是否增长 |
| 方块像纸片或塑料 | 确认已启用 RTX Remix Materials，暂时停用优先级更高的包，检查贴图和配套图覆盖 |
| 日志含 `NVIDIA driver is below the minimum supported by RTX Remix` | 驱动低于运行时要求，游戏会关闭。通过 NVIDIA 应用或[驱动页面](https://www.nvidia.com/en-us/drivers/)更新 |
| `/rtx status` 显示未初始化 | 查 `logs\latest.log` 中 `Failed to initialize RTX Remix renderer` 之后的具体错误，检查被点名的配置文件、DLL 或 OpenGL 扩展 |
| 笔记本回退原版、黑屏或异常缓慢 | 在 Windows「系统」「显示」「图形」中为本次选择的 `javaw.exe` 指定高性能独显，重新启动 |
| SmartScreen 提示 Prism 下载风险 | 核对来源，可从 [Prism 官网](https://prismlauncher.org/)自行安装，运行一次后让向导检测 |
| 找不到便携版 Prism | 手动指定含 `prismlauncher.exe` 的目录 |
| 远视距卡顿 | 降低游戏渲染距离。1.21.1 还可在 RTX Remix 图形设置中降低质量档 |
| 无法启动游戏 | 核对启动配置、游戏版本、加载器、Java 25 和 Windows 架构 |
| 同时安装其他模组后崩溃、黑屏或画面异常 | 用独立实例仅装本模组重试，再分批加入其他模组，优先检查渲染和区块加载相关模组 |

日志在所选游戏目录的 `logs\latest.log`。官方默认根目录为 `%APPDATA%\.minecraft`。Prism 的相对路径为 `instances\NVIDIA RTX Remix for Minecraft\.minecraft\logs\latest.log`，从向导安装的便携版目录、自己的便携版目录或 `%APPDATA%\PrismLauncher` 进入。可将路径粘贴到文件资源管理器地址栏。

## 报告问题

请注明安装包版本和复现步骤。世界内容、设置、命令、安装器和崩溃问题可查[项目问题区](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues)。涉及去噪、DLSS、帧生成、原生菜单或其他 RTX Remix 游戏也能复现的问题，提交到[运行时问题区](https://github.com/NVIDIAGameWorks/rtx-remix/issues/new?template=runtime_bug_report.yml)，说明游戏和 `remix-dxvk.log` 起始处的 `DXVK_Remix:` 版本行。

- 提供复现步骤、模组文件名和构建版本、游戏与加载器版本、启动器、GPU 和驱动。可用 `nvidia-smi` 查询显卡，`systeminfo` 查询系统类型，并注明笔记本是否由集显驱动屏幕。
- 列出启用的资源包和 `/rtx status` 输出。按 F2 截图，执行 `/rtx off` 后原地再拍一张，再用 `/rtx on` 恢复。图片在 `screenshots\`。
- 重新启动前保存 `logs\latest.log` 和 `rtx-remix\logs\remix-dxvk.log`，后者会在启动时覆盖，`Sentry session id` 可帮助匹配已提交的报告。
- 如有崩溃，整理 `crash-reports\`、`hs_err_pid*.log` 和 `crash\crash_report_*.txt`，检查敏感信息后上传。**不要附上 `.dmp`**，早期版本或完整转储可能含账号令牌。

## 更新

解压新包并运行 `install.bat`，选择升级。若要切换启动器则选安装。世界和个人设置保留，未改动的光照配置更新，手动编辑的配置保留。勾选材质包后，已有副本会替换为新版并保持启用状态。已有展示世界不覆盖，需要新副本时先备份并重命名旧目录。

缺少的随附配置和 `rtx.conf` 在下次启动时恢复。移除 `remix-sdk\` 或其中的 `d3d9.dll` 会触发运行时恢复。删除 `.rtx-remix-version` 强制重新解压运行时和 `rtx.conf`，现有作者配置仍保留。要还原某个随附光照配置，备份后移走该文件再启动。

## 卸载

运行 `install.bat`，选卸载。基础卸载清理目标模组、运行时、RTX Remix Materials 与 `rtx.conf`，保留其他模组、Fabric API、存档和自编的 `rtx-remix\` 配置。还可选择清理安装器管理的 Java、Prism 实例和便携版。**移除整个实例或便携版会删除其内部所有存档和配置，请事先备份。**

继续阅读[命令与按键](IN_GAME_GUIDE.zh-CN.md)、[相机路径](CAMERA_PATHS.zh-CN.md)、[资源包](RESOURCE_PACKS.zh-CN.md)和[场景配置](../packaging/rtx-remix/mods/minecraft-logic/README.md)。
