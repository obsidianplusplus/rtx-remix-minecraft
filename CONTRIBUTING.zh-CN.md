# 为 RTX Remix for Minecraft 贡献代码

[English](CONTRIBUTING.md) · **简体中文**

本项目采用 Apache License 2.0，欢迎社区参与。请一并查阅[英文贡献准则](CONTRIBUTING.md)。许可证与开发者来源证明以原文为准。

## 应该改哪个仓库

渲染链跨越两个仓库。先确定问题归属，再动手修改。

| 范围 | 位置和职责 |
|---|---|
| 原生运行时 | [dxvk-remix](https://github.com/NVIDIAGameWorks/dxvk-remix) 负责路径追踪、降噪、升频和 Remix C API |
| Java 接口和 JNI | [rtxremix-java](rtxremix-java/README.zh-CN.md) 提供与游戏无关的数据类型、参数转换和原生桥。Gradle 按 `packman/remix-sdk.packman.xml` 获取缺少的运行时 |
| 通用渲染器 | `renderer-core/` 负责原生场景资源、帧顺序、地形发布、实体、纹理、粒子、云、天空与共享策略 |
| 游戏集成 | `versions/<minecraft-version>/minecraft/` 负责该游戏版本的行为，同级加载器模块只负责注册、事件与 Mixin 签名适配及必要的接口实现 |

每个工作树都含全部支持的游戏版本。[项目清单](project-state.json)记录支持状态、共享集成和加载器。移植新版本时复用统一渲染器，只调整对应子目录。1.21.1 有 Fabric、Forge 和 NeoForge 三种适配器，其他组合见[版本表](docs/WINDOWS_ZH.md)。

JNI 封装和模组调用处应在同一个拉取请求中更新。固定运行时来自 NVIDIA 的 dxvk-remix 分支，涉及该分支的变更由维护者处理。可向 [RTX Remix 问题区](https://github.com/NVIDIAGameWorks/rtx-remix/issues)提议，也可在适用时向 dxvk-remix 提交拉取请求。匹配的运行时发布后，同步更新 SDK 清单、`rtxremix-java/native/include/remix_c.h`、JNI 桥、Java 接口、数据类型和模组调用处。不要单独修改复制的头文件或提前采用尚未发布的 API。

## 准备环境

[构建指南](docs/GETTING_STARTED.zh-CN.md)介绍工具链、运行时获取和部署、首次构建与 Prism 登录。JNI 桥针对特定 C API 编译，旧运行时可能加载成功后才报错。此改版的 Gradle 与原生桥使用 JDK 21，游戏使用 Java 25，编译 1.20.1 Forge 还需设置 `JDK17_HOME`。

## 从哪里读起

先读[多加载器架构](docs/MULTI_LOADER_ARCHITECTURE.zh-CN.md)，再按问题所在的渲染流程追踪源码。

1. `renderer-core/` 中的 `RendererFrameCoordinator` 管理捕获帧顺序，`RendererScene` 管理场景资源生命周期。
2. `MinecraftClientRuntime` 管理共享客户端生命周期，`MinecraftRuntime` 是捕获钩子的统一状态入口。
3. 加载器安装 `MinecraftPlatform`、`MinecraftTerrainHooks`、`MinecraftParticleHooks`、`MinecraftNetworking`、`MinecraftMenus` 等接口实现。加载器入口只做注册和转换，多处重复的行为归入版本共享层。
4. 纯核心测试放在 `renderer-core/test`，游戏共享集成测试放在 `versions/<version>/minecraft/test`，特定加载器的接线测试放在各自测试源码目录。

每个包按负责的功能命名，类级 Javadoc 记录设计理由。根目录 [AGENTS.md](AGENTS.md) 概括各渲染流程及必须保持的约束。

## 容易出错的规则

- **所有 Remix 调用都在渲染线程上执行。** 网格、实例、纹理、材质、灯光的创建、更新与销毁均调用原生运行时。工作线程只生产 CPU 数据，通过带世代号的有界队列交接。渲染线程先验证世代再发布。
- **保留实例在创建或修改后立即提交。** 运行时将实例保留到显式移除。地形和实体实例无需每帧重复提交，修改后漏掉提交会使场景看不到变化。
- **取消原版绘制必须保留其副作用。** 调用方预期的 GL、雾、光照贴图和帧缓冲最终状态都要维持。禁止取消 `WorldRenderer.render()` 的整体遍历，详见[取消原版绘制](#取消原版绘制)。
- **Mixin 包只放已配置的 Mixin。** 普通辅助类放进去可能导致加载世界时崩溃，`MixinPackageBoundaryTest` 会检查。
- **运行时文件清单必须一致。** 各架构原生编译任务、`setupRuntime`、`package` 和 `NativeExtractor` 对文件名与布局必须达成一致。
- **JNI 桥不依赖游戏。** `RemixJavaBoundaryTest` 禁止导入 `net.minecraft`、`net.fabricmc`、`net.minecraftforge`、`net.neoforged`。句柄用 `long`，经 JNI 调用 C API。新入口要标明是否需要直接 `ByteBuffer`，有此要求时不能传堆缓冲区。
- **API 变更同步到各层。** `StructType.java` 常量要与复制头文件、原生运行时一致。并行新增 API 的分支变基后要核对结构类型值冲突。详见[运行时与 Java API 变更](AGENTS.md#runtime-and-java-api-changes)。

## 代码标准

遵循周边代码风格，Java 接口层采用四空格缩进，命名参考 `rtxremix-java/src/com/nvidia/rtxremix/`。

### 注释

本版代码说明性注释使用简体中文。保留不易看出的设计理由、容易破坏的约束、公开方法参数、返回值和异常约定。不要记录开发过程、试错历史、临时调试线索、显而易见的循环或与本层无关的系统内部细节。优先改进命名和类型标注，注释解释代码本身无法表达的理由。

### 工程实践

- 在问题产生的层次修复。不要靠放宽容差、反复重试或吞掉异常掩盖不稳定行为。有预期错误就明确处理，意外错误应抛出。
- 拆分职责过多的方法，用具名步骤减少嵌套。保持公开接口精简，避免把实现细节泄漏到无关模块。
- 替换旧系统时完成迁移并移除旧实现。删除注释掉的代码块、未用的导入、孤立函数和重复分支。重命名要更新所有引用。
- 加入休眠后才成功通常意味着数据流有误。读界面控件才正确通常表示持久状态不同步。单独通过、成组失败要查共享可变状态。增加开关前要查清该路径为何执行。

新源码沿用仓库的 SPDX 头，示例如下。

```java
/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
```

PowerShell 脚本应为纯 ASCII 或带 UTF-8 BOM。`packaging/install.bat` 使用的 Windows PowerShell 5.1 对无 BOM 文件按系统 ANSI 代码页读取，可能在无关行报出解析错误。中文脚本保留 UTF-8 BOM，尤其是 `packaging/installer.ps1`。代码中的引号和分隔符使用 ASCII 字符。

### 取消原版绘制

在 `HEAD` 取消或通过 `@Redirect`、`@WrapOperation` 跳过绘制方法时，务必先用 `javap -p -c` 查看目标方法的头尾。遗漏 GL 状态可能只在某些驱动上拖慢 `Remix.Present`，画面仍看似正常。

- 入口检查回调、`RenderSystem`、`LightmapTextureManager.enable()` 和 `Framebuffer.beginWrite`。例如 `renderSky` 一开始就调用设置雾的 `Runnable`。
- 退出检查清理逻辑。`ParticleManager.renderParticles` 开启光照贴图和深度测试，末尾调用 `depthMask(true)`、`disableBlend()` 并关闭光照贴图。恢复调用方预期的最终变化。`renderLayer` 的 `startDrawing()` 与 `endDrawing()` 配对，跳过整个方法影响可能为零，只重放入口却会破坏状态。
- 纯读取或提前返回通常无需重放。例如 1.21.1 的无云高度维度会提前退出 `renderClouds`，无雨时会退出 `renderWeather`，`renderEntity` 先插值位置。每个版本都要重新检查。
- 只取消 Remix 替代的地形层、粒子、云等绘制。外层遍历提供相机、视锥、矩阵、帧缓冲、tick 插值、原地实体捕获和区段调度。验证注入和状态正确性，GPU 受限时帧时间不一定能反映渲染线程节省的开销。

### 阅读原版字节码

加载器按目标的官方名称编译共享代码。以 1.21.1 为例，配置位于 `versions/1.21.1/fabric/build.gradle` 与 `versions/1.21.1/forge/build.gradle`。用 `.\gradlew.bat :versions:1.21.1:fabric:genSources` 生成便于阅读的源码。精确核对应使用当前 Gradle 配置实际解析的游戏文件，确认命名空间是 Mojmap，避免误用旧的 Yarn 缓存。

查找某一描述符的全部调用点时，将完整 JAR 解压到仓库之外的临时目录。通配符可能无法跨目录匹配，导致漏掉子包。搜索完整描述符，对候选类反汇编，完成后清理临时文件。

### 验证 Mixin 注入

`run/logs/debug.log` 中的 `Mixing X from ... into net.minecraft...` 只能证明已注册，还要验证目标是否真的被改写和执行。Fabric 开发任务以 Mojmap 名称运行。在 `versions/1.21.1/fabric/build.gradle` 的客户端 `vmArgs` 临时加入 `-Dmixin.debug.export=true`，原版指南的调试任务为 `:versions:1.21.1:fabric:runClient`。对 `run/.mixin.out/class/<package path>/<Class>.class` 使用 `javap -p -c`。类在加载时导出，随后退出时崩溃不会影响已有导出。

`@Inject` 应合并一个 `handler$<id>$rtx-remix-renderer$<handler name>` 方法，并在目标偏移处出现调用。私有实例处理器用 `invokespecial`，静态处理器用 `invokestatic`。有调用却不执行时查原版视锥、维度、云模式和天气前置条件。开发导出与 `build/classes/` 使用 Mojmap，Fabric 最终 JAR 使用 intermediary。1.21.1 Forge 的 JarJar 使用 Mojmap，由 `verifyPackageJar` 检查。**1.20.1 Forge 使用 SRG**，须结合最终引用表和安装后的补丁字节码验证。完成后移除临时参数和导出文件。

## 测试

```powershell
.\gradlew.bat test "-PmcVersion=1.21.1"
```

根任务在所选版本的全部加载器类路径上检查 JVM 行为、数据约定与共享集成。可用 `-PmcVersion` 和 `-Ploader` 缩小范围。启动前也要检查正式分发文件。

```powershell
.\gradlew.bat package "-PmcVersion=1.21.1" -Parch=win64
```

Forge 打包检查最终 JarJar 是否包含嵌套的 MixinExtras 和相应元数据。1.21.1 要求处理过的 Mixin 配置保留 Mojmap 选择器且不带 SRG 引用表。`ForgeMixinContractTest` 针对带 Forge 补丁的映射类检查必需的字段、访问器、调用器、注入方法和注入点。不同命名空间的目标需按各自分发形式另验。

这些测试不跨 JNI，也不会绘制画面。`package` 需要桥和运行时，加载器开发启动前也会部署运行时。渲染变更应使用 `tools\rtx.bat launch --minecraft-version <version> --loader <loader-id>` 实际检查，评审时说明观察位置与结果，附同机位前后截图。

JNI 改动与调用方由根项目一起构建。原生桥输出到 `build/native/{win64|arm64}/`。Gradle 会获取缺少的固定版本运行时。本地 SDK 用 `.\tools\rtx.bat sdk local --path <runtime dir> --arch win64`，见[获取运行时](docs/GETTING_STARTED.zh-CN.md#获取运行时)。Packman 的 `remix-runtime/{win64|arm64}/` 是指向共享缓存的目录联接，禁止复制桥文件进去。不要提交 SDK 或构建产物。API 改动送审前还需启动游戏验证原生加载。

Python 工具有单独的入口。

```powershell
.\tools\rtx.bat check --tests
```

共享 uv 项目按 `tools/uv.lock` 运行 Ruff 格式和静态检查、ty 类型检查与 pytest，包括公开内容边界检查。需要 uv 0.13 以上和 Python 3.15 以上。此检查无需 GPU、世界、美术包或运行时。设置见[开发工具](tools/README.zh-CN.md)。发布前还要检查提交信息。

```powershell
$env:PUBLIC_COMMIT_RANGE = "main..HEAD"
.\tools\rtx.bat check --tests
Remove-Item Env:PUBLIC_COMMIT_RANGE
```

目标分支不同就相应更换 `main`。本地选项放进忽略的 `tools/config.local.json`。随仓库配置固定演示世界和美术包，默认不指定画质档。

标准单版本安装包使用 `.\gradlew.bat releaseArchive "-PmcVersion=1.21.1"`。组件部署到 `build/release/components/<loader-id>/`，两种架构的运行时各放一次到 `build/release/runtime/`，另有材质包、展示世界、安装器、文档和许可声明。安装器把所选组件与本机运行时合为独立 JAR。此改版的多版本中文 ZIP 另见[Windows 打包](docs/WINDOWS_ZH.md#从源码打包)。

世界和美术包使用 `tools/config.json` 中的 `world`、`resourcePack` 固定版本，修改它们也会影响下次发布。`.\gradlew.bat stageReleaseAssets "-PmcVersion=1.21.1"` 将各加载器的 JAR、两个内容包和安装包放入 `build/release-assets/`。普通 `build`、`test`、`package` 不下载世界与美术包。

### 画面对照

用同一个专用、干净的工作树测试两个修订版，让同一 Prism 实例保留存档、姿态与 `options.txt`。关闭客户端，分离检出对照修订版，运行 `tools\rtx.bat launch` 后截图，再回到功能分支重复。Java 接口与 JNI 源码随工作树切换。若运行时清单变化，用 `tools\rtx.bat sdk packman` 恢复该版固定运行时，或显式选择匹配的本地运行时。`packaging/rtx.conf` 也要匹配。工具会重建并安装每个版本，本工作树仍有客户端时会拒绝启动。

F1 隐藏 HUD 的同时也会隐藏第一人称手部。原版跳过 `HeldItemRenderer.renderItem` 时 Remix 无法从该调用捕获物品。比较手部或手持物品时不要按 F1，最后一条聊天命令后等 11 秒让文字消失。

[调试视图](docs/GETTING_STARTED.zh-CN.md#调试视图)可将几何和材质输入与最终着色图分开观察。索引以对应 dxvk-remix 源码为准。几何正常而最终画面异常时先读[渲染诊断](docs/RENDERING_DIAGNOSTICS.zh-CN.md)。

## 移植 Minecraft 版本

所有维护目标都位于 `versions/<minecraft-version>/`。按清单中的支持等级和加载器生成 CI 检查范围。

1. 在 `project-state.json` 中声明新目标。
2. 增加 `versions/<version>/minecraft/` 集成。
3. 仅为 API 有差异的部分添加加载器适配。
4. 执行该目标的构建、打包和相同素材的行为对照。
5. 在目标状态报告和拉取请求中记录实机验证。

使用同一可复现的世界、相机路径和镜头集对比不同加载器或版本。`tools\rtx.bat versions` 列出清单，`tools\rtx.bat target-status` 汇总自动检查、构建、产物和自动运行证据，不改写或生成源码。完成基准只说明测试能跑完，画面和行为是否一致仍由评审确认。

不要为少量版本差异引入 Stonecutter 或源码预处理器。共享边界承载稳定代码，Gradle 配置阶段选择版本和加载器，成品内不需要版本开关。只有多次移植后仍存在大量无法通过现有边界消除的重复代码，才值得重评预处理方案。

## 拉取请求

向本项目贡献时，派生本仓库，在独立分支开发并向 `main` 提交拉取请求。维护者在 GitHub 评审，必要时在 RTX 设备上运行。

- 每个请求只解决一项逻辑变更。无关的格式、重命名和清理单独提交。
- 提交标题用祈使句描述变更，例如“限制并行区段构建数量”。最终评审前把修订合回相应提交，保证每个提交都能独立构建。提交信息和拉取请求的标题、正文也会检查。
- 每个提交都要有 `Signed-off-by`，见[开发者来源证明](#开发者来源证明)。
- [构建工作流](.github/workflows/build.yml)在 GitHub 托管的 Windows 运行器上验证清单及各版本和加载器。`build` 与 `check` 共用构建与测试结果。打包还验证双架构 JAR 以及 win64 和 ARM64 桥 DLL 与 PDB 的对应关系。
- 工具任务运行 `tools\rtx.bat check --tests`，拉取请求同时扫描新增的提交信息。工作流只读且无需凭据，运行时来自公开 Packman。不要向工作流添加私有凭据。
- 发布包检查在本地运行 `releaseArchive`。性能改动请本地测试，在描述中提供数值、负载和画面核对结果。公开拉取请求不要求访问额外的 GPU 运行器。

合并需满足维护者审批要求。任何推送，包括变基，都会使已有审批失效。提交评审前先完成修订，必要时再为冲突变基。最终压缩为单个提交，按希望保留的提交说明撰写拉取请求正文。

## 发布

维护者先提高 `project-state.json` 的版本号并合入，再在 Actions 启动[发布工作流](.github/workflows/release.yml)。工作流用 `stageReleaseAssets` 构建目标版本的发行文件，并将校验后的两种架构 `remixbridge.dll` 和 `remixbridge.pdb` 上传为 `minecraft-bridge-release`。默认目标标签是 `v<mod-version>`，其他目标为 `mc/<minecraft-version>/v<mod-version>`。已发布标签不可改写。

草稿尚无标签。维护者根据上次发布以来的压缩提交撰写说明，在 RTX 机器上实际安装并做基本验证，再正式发布。GitHub 发布时创建标签，发布页同时记录更新历史。

## 开发者来源证明

本项目采用开发者来源证明（DCO），无需另签贡献者许可协议。每个提交都必须有 `Signed-off-by`，确认有权按项目许可提交这项工作。请阅读[英文 DCO 1.1 正文](CONTRIBUTING.md#developer-certificate-of-origin-11)。

```bash
git commit -s -m "Short description of the change"
```

Git 使用已配置的提交者姓名和邮箱。提交前检查身份。

```bash
git config user.name
git config user.email
```

使用真实姓名，签署邮箱应与提交作者邮箱一致。拉取请求里的每个提交都需签署。给最近的提交补签可用下面的命令。

```bash
git commit --amend -s --no-edit
```

为从 `main` 派生的分支中每个提交补签可用以下命令。

```bash
git rebase --signoff main
```

两种操作都会改写历史。更新远端前检查分支、协作者的提交和仓库规则，避免覆盖他人的工作。

## 报告问题

报告问题不要求先自行构建。按照[玩家指南](docs/PLAYING.zh-CN.md#报告问题)收集信息，区分[本项目](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues)和 [RTX Remix 运行时](https://github.com/NVIDIAGameWorks/rtx-remix/issues)的问题。dxvk-remix 自身不受理问题报告。JNI 相关故障请附 JDK 版本、Java 堆栈或已脱敏的原生崩溃日志。记录 F3 玩家坐标，手持物精度问题可能只在远离原点时发生。

## 贡献的许可

仓库采用 Apache License 2.0。完整条款见 [LICENSE](LICENSE)，署名见 [NOTICE](NOTICE)，其他组件的许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。引入第三方源码时同一请求内更新第三方声明并确认许可兼容。遵守本项目对 GPL、LGPL 和 AGPL 渲染模组源码的贡献约束。可参考设计思路，提交的实现须依据 Remix API 与 Minecraft 接口独立编写，并能按 DCO 确认提交权利。
