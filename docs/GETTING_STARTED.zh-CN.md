# 从源码构建和运行

[English](GETTING_STARTED.md) · **简体中文**

只想安装游戏模组时请看[玩家指南](PLAYING.zh-CN.md)。以下命令都从仓库根目录的 PowerShell 运行，另有说明的除外。使用 `git clone https://github.com/obsidianplusplus/rtx-remix-minecraft.git` 获取本版源码。

## 前置条件

| 项目 | 用途 |
| --- | --- |
| Windows 10 或 11，x64 或 ARM64 | 原生桥面向 Windows，需匹配本机的工具链 |
| JDK 21 | `JAVA_HOME` 指向 JDK 根目录，Gradle 使用它生成 Java 21 字节码，原生构建从中读取 `jni.h` |
| JDK 17 | 构建 1.20.1 Forge 47.4.29 或完整 Windows ZIP 时另设 `JDK17_HOME`，供 ForgeGradle 编译映射注入代码。保留 `JAVA_HOME` 指向 JDK 21 |
| Java 25 | `JAVA25_HOME` 指向含 `bin\javaw.exe` 的目录。开发工具还会检查 `%LOCALAPPDATA%\RtxRemixMinecraft\jdk-25`、Gradle 工具链和 Program Files 下的 Eclipse Adoptium、Microsoft、Java 目录 |
| Visual Studio 2022 Build Tools | 安装使用 C++ 的桌面开发工作负载，含 MSVC v143。交叉构建 ARM64 还要安装相应的 MSVC ARM64 工具。脚本优先使用默认工具集，缺少时选择最新可用工具集 |
| Git 与网络 | 第一次通过 Packman 下载锁定的原生运行时和大型纹理 |
| [uv](https://docs.astral.sh/uv/) 0.13 以上、Python 3.15 以上 | 用于开发工具。首次执行 `tools\rtx.bat` 可安装缺少的 uv，uv 可下载对应 Python |
| GeForce RTX 30 系列或更新显卡 | 运行和验证画面需要支持的显卡与驱动，纯 Java 编译不需要启动游戏 |
| [Prism Launcher](https://prismlauncher.org/) 9.0 以上 | 开发启动需登录拥有 Minecraft Java 版的 Microsoft 账号。开发工具不会替用户下载 Prism |

本地 x64 打包也支持设置 `LLVM_MINGW_HOME` 指向含 `bin\clang++.exe` 的 LLVM-MinGW UCRT 目录。只构建本地中文 Windows 安装包可直接读 [Windows 打包流程](WINDOWS_ZH.md#从源码打包)。

## 获取运行时

渲染前端需要含 `d3d9.dll` 和配套文件的原生运行时。它必须与 `rtxremix-java/native/include/remix_c.h` 的 C API 匹配。`packman/remix-sdk.packman.xml` 锁定对应版本。缺少 `remix-runtime/<arch>/` 时，Gradle 使用 `packman/` 内的引导程序从公开服务下载，无需凭据。首次开发启动通常无需手动运行 SDK 命令。

可选来源包括已打包 JAR 中的 `native/remix-sdk-<arch>/`、游戏首次解压的 `remix-sdk/` 和兼容的本地运行时构建。指定目录时应让它直接包含 `d3d9.dll`。

```powershell
.\tools\rtx.bat sdk local --arch win64 --path <runtime dir>
```

双架构通用包的两份运行时必须属于同一来源类型。`sdk local` 未给路径时依次查找上次记录的路径、忽略的 `tools/config.local.json` 中的 `sdk.localPath`、`../dxvk-remix/_output`。相对路径以模组仓库根为基准。

```json
{
    "sdk": {
        "localPath": "../my-runtime/_output"
    }
}
```

本地副本会写入 `.local-sdk-source` 标记，Gradle 即使发现锁定版本更新也不会覆盖。`tools\rtx.bat sdk status` 比较源和已暂存的 DLL，不能证明源构建成功或 API 匹配。若编译失败，旧 DLL 可能仍然存在。`sdk restage` 重新复制，`sdk packman` 明确恢复锁定包。不要直接修改 Packman 目录联接中的文件。

锁定运行时的对应源码可能尚未公开，只有公开仓库时优先使用已发布的包。能构建本地运行时时先比对 `public/include/remix/remix_c.h` 与本仓库副本，不能只检查 DLL 架构。必要时在运行时目录执行 `meson install -C <build-dir> --tags output` 刷新产物。

```powershell
# 在 dxvk-remix 仓库完成依赖设置后执行
.\build_dxvk.ps1 -BuildFlavour release -BuildSubDir _Comp64Release -Backend ninja -EnableTracy false
# 在模组仓库中用 sdk local 选择产物后执行
.\tools\rtx.bat sdk restage
.\tools\rtx.bat launch
```

本地构建脚本会安装到 `_output`。原生 Tracy 采集需要启用 `-EnableTracy true`。其他前置步骤和构建目标应查看对应运行时修订版的说明。

## 首次运行

在本版仓库中执行以下命令。开始 Gradle 构建前，先退出从同一检出目录启动的游戏，避免 DLL 被占用或替换正在使用的配置。

```powershell
.\tools\rtx.bat versions
.\tools\rtx.bat prism signin
.\tools\rtx.bat doctor
.\tools\rtx.bat launch
```

仓库已经包含 `rtxremix-java/` 的 Java 和 JNI 源码，无需递归检出。首次构建从 `packman/textures.packman.xml` 获取大型阴天纹理并缓存到 `remix-runtime/textures/`，只暂存声明的文件。动画水面法线由原生桥在启动时于内存中生成。

`launch` 获取运行时，调用 Gradle 构建所选加载器及原生桥，把模组、运行时、`rtx.conf`、场景配置与纹理装入当前检出目录专属的 Prism 实例，再通过 Prism 进入主菜单并等待游戏退出。Prism 控制台日志保存在其配置目录的 `logs` 中。不会改写 `%APPDATA%\.minecraft` 或其他实例。无参数 `tools\rtx.bat` 打开[开发面板](../tools/docs/LAUNCHER.zh-CN.md)，默认可进入锁定的演示世界。

`launch`、`run` 和 `world launch` 接受 `--minecraft-version` 与 `--loader`。默认 1.21.1 与 Fabric。加载器以[清单](../project-state.json)为准，Fabric 不需 Fabric API。启动会更新专属实例的游戏、加载器组件和模组集合。资源包顺序由低到高为原版、加载器内置资源、世界资源包、选定的美术包。旧的生成式 `rtx-remix` 基础包只有在元数据和纹理清单完全匹配时才清理。

### 登录 Prism

查找顺序为 `tools/config.local.json` 中的 `prism.executable`、安装器管理的 `%LOCALAPPDATA%\RtxRemixMinecraft\PrismLauncher`、PATH、`%LOCALAPPDATA%\Programs\PrismLauncher`。显式路径无效时直接报错。所用版本需在帮助中提供 `--world` 和 `--profile`。

安装版沿用 `%APPDATA%\PrismLauncher` 的登录状态，各检出目录按目录名和路径短哈希拥有独立的 RTX Remix Dev 实例。官方便携版把配置与固定名称实例放到当前检出的 `run-prism\`。**不要复制或上传 `accounts.json`，其中含有登录令牌。**

执行 `.\tools\rtx.bat prism signin`，在窗口中进入 Accounts、Manage Accounts、Add Microsoft，登录并关闭 Prism。安装版可跨工作树共享登录，便携版需分别登录。多个账号时可在本地设置中指定游戏档案名。

```json
{
    "prism": {
        "account": "<profile name>"
    }
}
```

工具仅读取类型、档案名、游戏所有权和激活标记。首次启动还会由 Prism 下载 Minecraft。已有同一 Prism 进程可能接管启动而丢失本次参数，因此应先关闭它。执行 `tools\rtx.bat doctor` 检查所选账号和阻碍启动的原因。

## 验证

进入世界输入 `/rtx status`，查看「渲染器：已初始化」「SDK：可用」。游戏目录 `logs/latest.log` 中查找 `RTX Remix renderer initialized successfully!`，确认没有 `Failed to initialize RTX Remix`。较早的 `RTX Remix Renderer mod setup complete` 只表示模组设置完成。

基础 PBR 纹理已经在 JAR 内，优先级低于用户包。新运行时首次编译着色器时场景可能暂时不完整。状态命令不报告原生着色器编译进度，判断就绪需观察画面是否稳定。

## 构建与打包

```powershell
.\gradlew.bat build "-PmcVersion=1.21.1"                         # 开发用 JAR
.\gradlew.bat test "-PmcVersion=1.21.1"                          # 加载器测试
.\gradlew.bat package "-PmcVersion=1.21.1" -Parch=win64          # 包含运行时的独立 JAR
.\gradlew.bat releaseArchive "-PmcVersion=1.21.1"                # 双架构安装包
.\gradlew.bat stageReleaseAssets "-PmcVersion=1.21.1"            # 汇总发布文件
```

根项目不应用加载器插件，统一读取 `project-state.json`。`-PmcVersion` 每次选一个游戏版本，PowerShell 中含点的参数要加引号。不传 `-Ploader` 时，根任务会聚合该版本已声明的加载器。没有嵌套的 Gradle 包装器。

```powershell
.\gradlew.bat build test "-PmcVersion=1.21.1" "-Ploader=fabric"
.\gradlew.bat build test "-PmcVersion=1.21.1" "-Ploader=forge"
.\gradlew.bat package "-PmcVersion=1.21.1" "-Ploader=neoforge" -Parch=win64
.\tools\rtx.bat launch --minecraft-version 1.21.1 --loader neoforge
```

开发工具默认 Fabric，可在 `tools/config.local.json` 中写 `"modLoader": "neoforge"`，也可用 `RTXREMIX_MOD_LOADER` 临时覆盖。`compileJava` 可单独检查编译，无需原生桥或运行时。普通 `build` 和 `test` 不暂存原生文件，开发 JAR 不能单独作为完整安装包。

| 命令 | 产物 |
| --- | --- |
| `package` | 所选游戏版本的每个加载器各一个双架构通用 JAR |
| `package -Ploader=forge` | 仅生成 Forge 的通用 JAR |
| `package -Parch=win64` | 各加载器仅打包 x64 运行时 |
| `package -Ploader=forge -Parch=arm64` | 单个加载器的 ARM64 产物 |
| `.\packaging\build-windows.ps1 -Arch win64` | 本地多版本安装包，按版本和加载器放置组件，同一架构只存一次 |

独立 JAR 输出至对应模块 `build/distributions/`，开发版在 `build/libs/`。根项目负责原生编译、获取 SDK 与 `setupRuntime`。打包嵌入原生运行时、配置和纹理。`verifyPackageJar` 会拒绝 PDB 符号和 Python 解释器、绑定文件，运行时符号单独发布。

标准 `releaseArchive` 将校验过的加载器组件放入 `build/release/components/<loader-id>/`，各架构运行时放在 `build/release/runtime/`。安装时组装本机架构的独立 JAR。`fetchReleaseContent` 从 `tools/config.json` 的 `resourcePack.package`、`resourcePack.version`、`world.name`、`world.version` 取得额外内容，放入 `remix-runtime/art-pack/` 和 `remix-runtime/world/`。材质包版本应为 `1.2.3` 形式，世界可以带 `v` 前缀。`materialsArchive` 和 `worldArchive` 连同 `packaging/content/` 中的文件打包。`stageReleaseAssets` 将各通用 JAR、两个附加包和安装器收集到 `build/release-assets/`。普通构建、测试和打包不下载世界与美术包。

## 工具与持续集成

```powershell
.\tools\rtx.bat check --tests
```

此命令使用 `tools/uv.lock` 运行 Ruff 格式检查与静态检查、ty 类型检查和 pytest，包括公开边界测试。不会启动游戏。不带 `--tests` 时只做静态检查。配置从共享默认值、基准默认值、本地配置、所选测试场景到命令行依次覆盖。默认未强制画质预设。

拉取请求与推送到 main 触发 [Windows 构建流程](../.github/workflows/build.yml)，按清单运行构建和测试。构建检查还验证打包、桥接 DLL 与 PDB 匹配，工具检查包括新增提交信息扫描。GPU 基准和画面验证仍须本地运行。[发布工作流](../.github/workflows/release.yml)由维护者手动启动，另存 `minecraft-bridge-release` 符号产物。

## 选择启动方式

- 日常开发使用 `tools\rtx.bat launch` 或开发面板的专属 Prism 实例。Fabric 的标准 Gradle 调试任务使用单独的 `run/`，存档和选项互不相通。
- 单独部署到已有游戏目录时使用 `install`。目标必须已配置匹配的游戏和加载器。此命令不构建、不安装加载器、不启动游戏，也不是 `launch` 的前置步骤。

```powershell
.\gradlew.bat build "-PmcVersion=1.21.1" "-Ploader=fabric"
.\tools\rtx.bat install --minecraft-version 1.21.1 --loader fabric
# 也可以把两条命令中的加载器同时改为 forge 或 neoforge
```

用 `--game-dir DIR` 指定目标，`--arch win64` 或 `--arch arm64` 指定架构。路径从仓库根解析。缺省架构先取 `REMIX_ARCH`，再取主机架构。需已有 `remix-runtime/<arch>/` 和 `build/native/<arch>/` 下的桥。

命令复制最新匹配的非源码开发 JAR、原生桥、配置、运行时纹理以及必要时的 SDK，保留作者新增配置。识别并清理旧 `rtx-remix-labpbr`，把原版和内置资源排在用户包之下。未变动的 SDK 不重复复制。`REMIX_BUILD` 可指定含 `d3d9.dll` 的自定义运行时，`REMIX_FORCE_SDK_COPY=1` 强制完整复制。完整参数见 `.\tools\rtx.bat install --help`。

## 性能分析

JFR 可使用任意运行时记录 Java 阶段。原生 Tracy 区域需要支持 Tracy 的版本。`tools\rtx.bat run` 自动记录 JFR，交互客户端通过 `launch.jvmArgs` 设置采集参数。参见[分析工具](../tools/docs/PROFILING.zh-CN.md)。

## 调试视图

Prism 会把相关环境变量传给游戏。使用启动环境覆盖，不要改每次部署都会刷新的 `rtx.conf`。

```powershell
$env:DXVK_RTX_DEBUG_VIEW_INDEX = 51
.\tools\rtx.bat launch
# 下一次正常启动前移除覆盖
Remove-Item Env:DXVK_RTX_DEBUG_VIEW_INDEX
```

| 索引 | 锁定运行时中的视图 |
| --- | --- |
| 0 | 正常图像 |
| 12 | 纹理坐标 |
| 15 | 几何法线 |
| 30 | 自发光辐亮度 |
| 51 | `DEBUG_VIEW_VOLUME_PREINTEGRATION`，预积分体积入散射 |
| 277 | 几何哈希，每个不同网格一种颜色 |

索引在启动时读取，变更需重启。编号以实际 dxvk-remix 修订版中的 `DEBUG_VIEW_*` 定义为准。测试雾光贡献时可配合 `/weather thunder` 与视图 51。另见[渲染诊断](RENDERING_DIAGNOSTICS.zh-CN.md)。

## 试用原生运行时选项

游戏目录的 `dxvk.conf` 适合试验 `d3d9.*` 交换链参数、`dxvk.enableAftermath` 等。它的优先级低于内置应用默认值及 `rtx.conf`。`DXVK_CONFIG_FILE` 可用逗号分隔路径重定向，Remix 对应用 `DXVK_RTX_CONFIG_FILE`。启动安装和基准旧状态隔离均不清除此文件，用完请移走，以免影响后续测量。需要动态渐变的选项放入场景配置层。

`DXVK_HUD=fps,frametimes` 或配置中的 `dxvk.hud = fps,frametimes` 在呈现时绘制统计，帮助识别旧场景与合成器重复整帧。正式测量前关闭。要确认 DLSS 库版本，请查看已加载模块或 `nvngx_dlss.dll`、`nvngx_dlssd.dll`、`nvngx_dlssg.dll`、`nvngx_dlssnr.dll`。

## 多工作树

`git worktree add` 包含受版本控制的 Java、JNI 源码，但不含被忽略的运行时、存档和选项。安装版 Prism 沿用登录并创建独立实例，便携版另行登录。移除工作树前保存所需存档，退出该客户端和 Prism，执行 `gradlew.bat --stop` 释放文件，再用 `git worktree remove <path>`。

## 常见问题

| 现象 | 处理 |
| --- | --- |
| 找不到 `vswhere.exe`、`vcvarsall.bat` 失败 | 检查 Visual Studio 与桌面 C++ 工作负载 |
| 缺少 `JAVA_HOME` 或 `jni.h` | 指向 JDK 21 根目录，不能用 JRE |
| 无法获取 SDK 或纹理 | 检查 Packman 网络、锁定文件及错误中指出的缓存目录。切勿写入目录联接中的共享包 |
| 找不到 Prism、登录失败或提示正在运行 | 核对 `prism.executable`、账号和游戏所有权，登录后关闭选定的 Prism |
| 找不到 64 位 Java 25 | 设置匹配架构的 `JAVA25_HOME`，保留 `JAVA_HOME` 为 JDK 21 |
| `JAVA_TOOL_OPTIONS` 没有效果 | Prism 会移除该变量，改用 `launch.jvmArgs` |
| 原生初始化错误码 8 或 `INCOMPATIBLE_VERSION` | 对齐头文件与运行时，执行 `sdk packman` 或重新暂存匹配版本并重建桥。缺少必需的虚表尾项也会触发此错误 |
| `UnsatisfiedLinkError` 提到 `remixbridge` | 核对架构、桥是否重新编译及加载路径。SDK 旧副本用 `sdk restage` 刷新 |
| 发布内容下载失败 | 检查材质包 `pack.mcmeta`、世界 `world/level.dat`、版本命名和网络 |
| 双架构包报告混合来源 | 两架构统一使用 Packman 或本地副本 |
| ARM64 工具集缺失 | 安装 ARM64 C++ 工具。仅检查 x64 时可用 `verifyPackageJar -Parch=win64`，该任务不代替测试 |
| 文件名过长 | 选更短的检出路径，或在克隆前启用 Git 长路径支持 |
| `DRIVER_VERSION_BELOW_MINIMUM` | 更新驱动。降低 `dxvk.nvidiaMinDriver` 可能触发不支持的 GPU 路径 |
| API 变化后 `REMIX_DEVICE_WAS_NOT_REGISTERED` | 停止继续调用，先核对头文件、桥与运行时的 `remixapi_Interface` 布局 |
| 高视距尖峰 | 检查 JVM 参数与堆上限是否被本地配置覆盖，再采集 GC 与帧时间 |
| `/rtx off` 更慢 | 关闭后原版 GL 仍经 Remix 交换链以全分辨率绘制，开启时可能使用 DLSS 较低内部分辨率。开关不构成纯原版基线 |

继续阅读[贡献准则](../CONTRIBUTING.zh-CN.md)、[开发工具](../tools/README.zh-CN.md)、[调优](TUNING.zh-CN.md)和[多加载器架构](MULTI_LOADER_ARCHITECTURE.zh-CN.md)。
