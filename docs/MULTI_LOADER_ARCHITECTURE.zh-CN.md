# 多加载器与多版本架构

[English](MULTI_LOADER_ARCHITECTURE.md) · **简体中文**

一套渲染器通过不同加载器的适配层接入游戏。根目录 [project-state.json](../project-state.json) 声明每个 Minecraft 目标及其加载器。可用组合见[版本表](WINDOWS_ZH.md)。

## 职责划分

1. `renderer-core/` 负责 Remix 场景策略、资源、帧顺序、队列和预算，不依赖游戏或加载器。
2. `versions/<version>/minecraft/` 实现该游戏版本共享的捕获、生命周期、菜单、网络和渲染输入转换。
3. `versions/<version>/<loader>/` 只放注册、元数据、钩子签名转换和真实存在的加载器差异。
4. 宿主图形实现处理窗口、图形 API、帧缓冲传输与呈现。当前 Minecraft 宿主使用 Windows/OpenGL，场景渲染器不应绑定这些假设。

多个加载器有相同策略时移到共享层。Fabric 使用 Fabric Loader 入口和原版 Mixin，捕获原版烘焙模型，既不依赖 Fabric API，也不调用 Fabric Renderer API 处理自定义模型。Forge 使用 JarJar 并校验映射。NeoForge 生成普通模块 JAR。Fabric 和 Forge 共用原版区段编译器 Mixin，NeoForge 的补丁改变签名，由小型 Mixin 转交同一捕获实现。

## 构建清单

带模式版本号的清单记录模组版本、默认游戏版本和以版本号为键的映射。各版本声明支持等级、共享集成模块、默认加载器、Java 字节码目标 `javaTarget`、游戏运行时 `javaRuntime` 及加载器列表。每项加载器声明 Gradle 模块和任务、产物、元数据、Prism 组件、依赖版本与实现标识。

构建、工具、CI 和安装器都应枚举清单。未知模式、重复 ID、缺失实现或模块路径不一致应明确报错。添加加载器只需添加声明、模块和真正不同的适配行为。默认目标保留 1.21.1 与 Fabric，可选项随清单变化。

## 构建、工具与发布

根 Gradle 项目不应用加载器插件。共享约定负责公共源码、测试、许可、运行时文件和打包校验。每个加载器自己管理插件和重映射检查。`-PmcVersion` 选择游戏版本，`-Ploader` 可进一步限制为一个加载器。产物只包含该目标需要的源代码。

`renderer-core` 使用 Java 8 语法子集，方便旧版游戏复用。当前目标用 JDK 21 运行 Gradle、构建原生桥并输出 Java 21 字节码。1.20.1 Forge 的映射注入代码另外使用 `JDK17_HOME` 指定的 JDK 17 编译。发行向导和开发 Prism 使用 Java 25 运行游戏。

Gradle 8.11.1、ForgeGradle 6 与 Fabric Loom 1.9 是配套的兼容基线。升级时应一起检查所有目标的配置、构建、测试和打包，不能只看单个加载器。

```powershell
.\gradlew.bat build "-PmcVersion=1.21.1" "-Ploader=fabric"
.\gradlew.bat package "-PmcVersion=1.21.1" "-Ploader=forge"
tools\rtx.bat launch --minecraft-version 1.21.1 --loader neoforge
```

CI 从检出目录的清单生成任务矩阵，逐个构建和测试。标准打包为每个组合生成一个双架构通用 JAR。JAR 文件名包含模组版本、游戏版本和加载器 ID。标准安装包名包含游戏和模组版本。发布文件数由清单中的加载器数和该目标的附加内容共同决定。

## 版本目录

| 示例 | 共享和覆盖规则 |
| --- | --- |
| `versions/1.21.1/` | `minecraft/` 共享集成，旁边有 `fabric/`、`forge/`、`neoforge/` |
| `versions/1.21.4/` | 复用 1.21.1 的兼容实现，按新渲染接口覆盖同名类，提供 Fabric |
| `versions/1.21/` | `minecraft/sources.gradle` 复用 1.21.1 的游戏集成、所选加载器适配和测试 |
| `versions/1.20.6/` | 复用兼容类，覆盖区块构建、顶点处理、资源标识符、数据包目录等差异 |
| `versions/1.20.5/` | 复用 1.20.6 集成并使用本版依赖，仅声明 Fabric 和 NeoForge |
| `versions/1.20.3/`、`versions/1.20.4/` | 共用 1.20.4 集成，按各自游戏包和映射构建 Fabric 模组 |
| `versions/1.20.1/` | 基于 1.20.4 集成，保留原版可见性计算，提供 Fabric 和 Forge |

每个目标独立解析依赖和映射、编译并测试。移植时新增清单项、游戏集成与适配层，复用核心。`tools\rtx.bat versions` 列出清单，`tools\rtx.bat target-status` 汇总所选目标的契约、构建、产物与自动运行证据。两者只读取状态，存在日志不能证明视觉一致。

## 行为一致性

对于相同游戏状态，应检验场景决策、资源所有权和可见结果。固定的世界、相机路线与静态镜头可跨版本和加载器比较。自动化测试检查契约和产物，实际画面需要在游戏内使用相同场景复核。

## 为何没有源码预处理器

稳定渲染逻辑、游戏集成和加载器差异已经分层。Gradle 在配置时选择模块，Java 源码不需要版本条件分支。只有反复移植中出现现有边界无法吸收、且能量化的重复劳动，才值得重新评估 Stonecutter 等工具。
