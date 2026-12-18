# RTX Remix for Minecraft

[English](README.md) · **简体中文**

在 GeForce RTX 显卡上用 NVIDIA RTX Remix 的实时路径追踪渲染 Minecraft Java 版。

**从这里开始**　[Windows 版本表与安装步骤](docs/WINDOWS_ZH.md) · [玩家指南](docs/PLAYING.zh-CN.md) · [从源码构建](docs/GETTING_STARTED.zh-CN.md)

**Minecraft 26.4.1 测试版**　可选 Fabric Loader 0.20.1、Forge 68.0.0 或 NeoForge 26.4.1.0-beta。游戏统一使用 Java 25。Windows 上默认使用 OpenGL，手动指定 Vulkan 时保留原版画面。要使用光追，请改为默认或 OpenGL 并重启游戏。在聊天栏输入 `/rtx status` 查看状态，用 `/rtx off` 和 `/rtx on` 切换，`/rtx settings` 打开原生图形设置。选择版本前请查看[测试版限制](docs/WINDOWS_ZH.md#2641-测试版)。

## 本版与 NVIDIA 官方仓库的区别

本项目在 NVIDIA RTX Remix for Minecraft 的基础上独立维护。下表以原项目的 1.21.1 版本为对照，安装时请核对仓库名称和文件名。

| 项目 | NVIDIA 原版 | 此改版 |
| --- | --- | --- |
| 游戏版本 | 1.21.1，支持三种加载器 | 9 个游戏版本、19 种游戏与加载器组合，见[版本表](docs/WINDOWS_ZH.md)和[构建清单](project-state.json) |
| Java | 使用 Java 21 | 游戏统一使用 Java 25。26.4.1 编译目标为 Java 25，表中 1.20.x 与 1.21.x 的编译目标为 Java 21 |
| Fabric | Fabric Loader 和 Fabric API | 仅需 Fabric Loader。依赖 Fabric Renderer API 的第三方模型仍需验证 |
| Windows 安装 | 已支持官方启动器和 Prism | 增加中文引导、Java 路径选择、经典版与商店版配置选择、自定义游戏目录、安装预览和配置备份 |
| 游戏和图形 | 英文界面、命令反馈与 Remix 渲染 | 增加中文设置和命令反馈、启动与显卡兼容性诊断，调整方块轮廓和附魔物品的渲染 |

**已验证范围**　Windows x64 的构建、自动化测试和隔离安装使用了加载器生成的真实版本文件与临时配置。使用 Minecraft 官方启动器和 Java 25，已在 1.21.1 Fabric、26.4.1 Fabric 和 26.4.1 NeoForge 中成功进入世界并开启光追。26.4.1 Forge 已通过构建和安装检查，尚未进游戏验证。尚未在 ARM64 实机验证，也不能据此认定所有其他模组兼容或所有 Windows 问题均已解决。切换版本前请备份世界，尤其不要用旧版直接打开新版存档。

## 使用前须知

项目仍处在测试阶段。最初为技术演示开发，主要针对 [BlockWorks](https://www.blockworks.uk/) 为此制作的[展示世界](#展示世界与材质包)调校。请查看[已知问题](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues)。

- **模组兼容性**　更改渲染或区块加载流程的其他模组尤其容易冲突。先在单独实例中测试。
- **完整生存流程**　展示世界之外的方块、生物、维度和特殊场景覆盖较少，画面或性能可能不理想。
- **版本选择**　默认目标是 1.21.1。实验性版本中，1.20.1 提供 Fabric 和 Forge，1.20.3、1.20.4 与 1.21.4 提供 Fabric，1.20.5 提供 Fabric 和 NeoForge，1.20.6、1.21 和 26.4.1 提供全部三种加载器。请按[版本表](docs/WINDOWS_ZH.md)选择匹配的组合，表外版本暂未提供。

遇到问题请先[整理复现信息](docs/PLAYING.zh-CN.md#报告问题)。欢迎参与[贡献](#参与贡献)。

## 获取安装包

本版使用 [Windows 打包脚本](packaging/build-windows.ps1) 生成的 ZIP。x64 包的文件名以 `-win64-zh-CN.zip` 结尾，包含渲染器与对应架构的原生运行时，不含游戏、展示世界和可选材质包。没有现成安装包时，按[构建指南](docs/GETTING_STARTED.zh-CN.md)生成。源码压缩包不能直接安装。

请从[本仓库的发布页](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases)获取已发布的安装包。向导会按所选加载器和本机架构组装独立 JAR，不能单独安装组件目录中的文件。

## 四步安装

1. 完整解压。使用官方启动器时，登录并运行一次目标版本，再退出游戏和启动器。
2. 双击 `install.bat`。依次选择游戏版本、操作、官方启动器或 Prism、渲染器、加载器和 Java 25。若包中有可选内容，可一并勾选。核对配置与游戏目录，按 Y 确认。
3. 重新打开启动器并登录，选择完成页列出的启动配置或 Prism 实例。
4. 在单人游戏中创建测试世界。在聊天栏输入 `/rtx status` 检查初始化状态。若已安装与当前版本兼容的展示世界，也可选择 **NVIDIA RTX Demo**。

启动器选择、手动安装、更新、卸载和故障排查见[玩家指南](docs/PLAYING.zh-CN.md)。

## 系统要求

- Windows 10 或 11，架构为 x64 或 ARM64。安装包、Java 与系统架构必须匹配。
- 拥有 Minecraft Java 版的 Microsoft 账号及[已适配的游戏版本](docs/WINDOWS_ZH.md)。
- GeForce RTX 30 系列或更新的 GPU，NVIDIA 驱动 616.92 或更新版本。
- 安装过程预留约 5 GB 可用空间，完成后通常占约 3 GB。建议系统内存至少 16 GB。
- 安装期间需要联网获取缺少的组件。

安装程序可使用现有的 Java 25，也可下载它，并负责加载器和 RTX Remix 运行时。Fabric 版不依赖 Fabric API，其他模组已安装的 Fabric API 会保留。

开发时 Gradle 和原生桥使用 JDK 21。请将 `JAVA25_HOME` 指向完整的 JDK 25，用于编译 26.4.1 和运行 Java 25 测试。构建 1.20.1 Forge 时另设 `JDK17_HOME` 指向 JDK 17。详见[Windows 构建步骤](docs/WINDOWS_ZH.md#从源码打包)。

## 崩溃报告与隐私

模组本身不收集数据。附带的 RTX Remix 运行时可向 NVIDIA 发送基本会话信息和崩溃报告。首次使用向导中两项默认勾选，支持 RTX Remix 图形设置菜单的版本也可在 Permissions 页更改。[玩家指南](docs/PLAYING.zh-CN.md#崩溃报告与隐私)列出了具体内容。

## 功能

以下功能以默认版 1.21.1 为准。26.4.1 测试版可捕获地形、水面、实体与手持模型、四边形粒子、天空、云及部分方块光源，尚未提供铜信标、相机路径和游戏内设置页面。

- **路径追踪**　方块、生物和物品都参与光照计算。墙面反射、玻璃透光、火把照明、阴影和邻近方块的颜色反射随环境变化。
- **随环境变化的画面**　昼夜、天气与水下环境各有光照。作者可以为特定地点指定外观，玩家经过时自动生效。
- **铜信标**　可以放置或手持的定向灯。光束会照亮墙面、雨滴和经过的实体。
- **相机漫游**　走一遍路线即可录制，再播放用于视频制作或同一机位的前后对比。
- **游戏内设置**　在选项中调整距离、帧率、天空、光照、曝光和材质，并可打开 Remix 原生图形设置选择质量档。

## 展示世界与材质包

完整发行包可附带两个独立下载项。本地 Windows 安装包不含这两项。26.4.1 测试版读取当前游戏的方块图集，未内置 1.21.1 的基础 PBR 材质。使用旧版展示世界或资源包前请先核对兼容性。

- **RTX Remix Materials** 由 NVIDIA 美术团队制作。安装程序把它放在模组内置材质之上、个人资源包之下。1.21.1 缺少该包时仍会使用内置的基础 PBR 材质。法线和高光图符合 [LabPBR 标准](https://shaderlabs.org/wiki/LabPBR_Material_Standard)，其他支持该标准的渲染器也可能适用，但只在本项目中测试过。`_sss` 次表面散射图是本项目的扩展，见[资源包制作](docs/RESOURCE_PACKS.zh-CN.md)。
- **RTX Remix Showcase World** 是由 BlockWorks 制作的调校场景，可在其[官网](https://www.blockworks.uk/)、[YouTube](https://www.youtube.com/@BlockWorksYT)、[X](https://x.com/BlockWorksYT) 和 [Instagram](https://www.instagram.com/blockworks/) 了解作品。安装后的存档名为 **NVIDIA RTX Demo**，安装程序不会覆盖已有世界。

若已取得 `RTX-Remix-Materials-<version>.zip` 或 `RTX-Remix-Showcase-World-<version>.zip`，可按[手动安装](docs/PLAYING.zh-CN.md#手动安装)操作。先确认存档适用于目标版本。

## 文档导航

| 目标 | 指南 |
| --- | --- |
| 安装、更新、修复、卸载 | [玩家指南](docs/PLAYING.zh-CN.md) · [安装向导](packaging/INSTALL.md) |
| 多人游戏 | [服务器和客户端](docs/PLAYING.zh-CN.md#多人游戏) |
| 调整渲染器、查命令和按键 | [设置](docs/SETTINGS.zh-CN.md) · [游戏内指南](docs/IN_GAME_GUIDE.zh-CN.md) |
| 制作地图与材质 | [场景配置](packaging/rtx-remix/mods/minecraft-logic/README.md) · [资源包](docs/RESOURCE_PACKS.zh-CN.md) |
| 录制相机路径 | [相机路径](docs/CAMERA_PATHS.zh-CN.md) |
| 从源码开发 | [入门](docs/GETTING_STARTED.zh-CN.md) · [多加载器架构](docs/MULTI_LOADER_ARCHITECTURE.zh-CN.md) · [开发工具](tools/README.zh-CN.md) |
| 调优和定位渲染异常 | [调优](docs/TUNING.zh-CN.md) · [渲染诊断](docs/RENDERING_DIAGNOSTICS.zh-CN.md) |
| 报告问题 | [模组问题](docs/PLAYING.zh-CN.md#报告问题) · [安全政策](SECURITY.md) |
| 参与开发、查看更新 | [贡献准则](CONTRIBUTING.zh-CN.md) · [发行记录](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases) |

## 源码与工具目录

| 路径 | 职责 |
| --- | --- |
| `renderer-core/` | 加载器无关的渲染行为、资源、帧顺序与核心测试 |
| `versions/<version>/minecraft/` | 对应游戏版本共享的捕获、游戏集成、界面与测试 |
| `versions/<version>/<loader>/` | 对应游戏版本的薄适配层 |
| [`rtxremix-java/`](rtxremix-java/README.zh-CN.md) | 不依赖 Minecraft 的 Java 接口与 RTX Remix C API 的 JNI 桥 |
| `tools/` | 开发启动器、基准测试、性能分析、SDK 准备与开发版安装 |
| `packman/` | Packman 引导程序和运行时版本锁定 |
| `packaging/` | 多加载器安装程序、默认配置与分发文件 |
| `docs/` | 玩家、创作者和源码构建指南 |

NVIDIA 在仓库之外维护的部分发布与持续集成工具，公开 Gradle 构建、开发工具和已安装模组均不需要。

## 参与贡献

欢迎补充其他模组的兼容性、实际游玩场景与不同硬件的性能数据。请在开发分支提交拉取请求。每个提交用 `git commit -s` 签署[开发者来源证明](https://developercertificate.org/)，无需另签贡献者许可协议。详见[贡献准则](CONTRIBUTING.zh-CN.md)。

渲染行为放在 `renderer-core/`，游戏集成放在版本目录。加载器模块只负责注册、签名适配和真正存在差异的服务。根项目根据 `project-state.json` 枚举构建、测试、打包和发布目标。详细约束见[架构指南](docs/MULTI_LOADER_ARCHITECTURE.zh-CN.md)与 [AGENTS.md](AGENTS.md)。

## 许可与商标

本项目采用 Apache License 2.0（`Apache-2.0`）。请阅读 [LICENSE](LICENSE)、[署名说明](NOTICE)和[第三方声明](THIRD_PARTY_NOTICES.md)。发布的模组 JAR 和安装包中的 NVIDIA 运行时组件另有许可条款，以原文为准。

本项目不是 Minecraft 官方产品，未经 Mojang 或 Microsoft 批准，与两者无关联。Minecraft 是 Mojang Synergies AB 的商标。NVIDIA、GeForce 和 RTX 是 NVIDIA Corporation 在美国及其他国家或地区的商标或注册商标。
