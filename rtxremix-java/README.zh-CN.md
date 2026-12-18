# RTX Remix 的 Java 接口与 JNI 桥

[English](README.md) · **简体中文**

`rtxremix-java` 封装 NVIDIA RTX Remix C API。它向 Java 提供运行时操作、数据结构与句柄，通过 JNI 转换参数，加载由 [dxvk-remix](https://github.com/NVIDIAGameWorks/dxvk-remix) 构建、单独分发的原生运行时。上层应用负责理解游戏状态，运行时负责渲染。

该层独立于 Minecraft，禁止导入 `net.minecraft`、`net.fabricmc`、`net.minecraftforge` 或 `net.neoforged`。每个声明的加载器构建均通过 `minecraft/test/java/com/nvidia/rtxremix/minecraft/RemixJavaBoundaryTest.java` 检查依赖边界。

## 组件

下表路径均相对 `rtxremix-java/`。

| 路径 | 职责 |
|---|---|
| `src/com/nvidia/rtxremix/RemixAPI.java` | 面向 Java 的运行时接口 |
| `src/com/nvidia/rtxremix/RemixBridge.java` | 静态 JNI 入口 |
| `src/com/nvidia/rtxremix/` | 数据对象、构建器、常量和句柄 |
| `native/remixbridge.cpp` | 加载运行时、转换 JNI 参数并调用 C API |
| `native/water_normals.h`、`native/water_normals.cpp` | 在内存中按确定性算法生成水面法线 |
| `native/include/remix_c.h` | 从固定版本运行时复制的 C API 头文件 |
| `native/build_native.bat` | 用 MSVC 为 Windows x64 或 ARM64 构建原生桥 |

原生桥加载 `d3d9.dll`，调用 `remixapi_InitializeLibrary`，再通过取得的 C API 接口转发 Java 操作。Java 侧的原始句柄用 `long` 表示。需要直接 `ByteBuffer` 的原生方法禁止传入堆缓冲区，每个新 JNI 入口都要注明缓冲区要求。此处没有 JNA 接口表。

## 多项目构建

[项目清单](../project-state.json)声明的每个加载器模块都把此处的 Java 源码与模组一起编译。根项目不应用加载器插件，负责编译 `remixbridge.dll`。所有子项目共用根目录的 Gradle 包装器，没有独立的 Java 包装层构建或示例启动器。依赖方向从模组指向 JNI 桥。

构建需 Windows、设置 `JAVA_HOME` 指向 64 位 JDK 21、安装 Visual Studio C++ 工具。运行还需要兼容的 NVIDIA RTX 显卡和匹配 C API 头文件的运行时。本版游戏进程使用 Java 25。完整 Windows 包中 1.20.1 Forge 的映射注入另需 `JDK17_HOME` 指向 JDK 17。下表路径相对仓库根目录。

| 路径或命令 | 职责 |
|---|---|
| `packman/remix-sdk.packman.xml` | 已发布运行时的固定版本 |
| `packman/` | 包版本及 Packman 引导程序 |
| `tools\rtx.bat sdk` | 选择 SDK 来源、保存和刷新本地快照 |
| `remix-runtime/{win64,arm64}/` | 被 Git 忽略的运行时目录联接或本地快照 |
| `build/native/{win64,arm64}/` | 被 Git 忽略的原生桥构建产物 |

从仓库根目录执行以下命令。

```powershell
.\gradlew.bat build
.\gradlew.bat test
.\tools\rtx.bat launch
```

根项目的 `build` 和 `test` 汇总选定目标的加载器模块，不部署原生文件。开发启动及加载器的 `package` 任务自动获取缺失的运行时，再与独立构建的桥组合。Packman 目录通过只读联接指向共享缓存，必须放在 `build/` 之外，也不能写入桥的产物。本地运行时使用快照副本。SDK 文件和原生产物均不提交。

仅构建桥时执行 `.\gradlew.bat compileNativeWin64`，ARM64 对应 `compileNativeArm64`。也可执行 `.\rtxremix-java\native\build_native.bat x64`，交叉编译时传 `arm64`。默认使用 `rtxremix-java/native/include/remix_c.h`，可用 `REMIX_INCLUDE` 指定另一头文件目录。前置条件、本地与发布版 SDK 工作流程及打包见[构建指南](../docs/GETTING_STARTED.zh-CN.md)。

## API 变更流程

1. 先在 dxvk-remix 实现渲染行为与 C API 变更。此处只保留 Java 类型与 JNI 参数转换，避免引入应用依赖。
2. 匹配的运行时发布后，一起更新仓库根目录的 `packman/remix-sdk.packman.xml` 和复制的头文件。固定版本可能领先于 dxvk-remix 的 `main`，不要单独改头文件。
3. 在同一个拉取请求中更新 `native/remixbridge.cpp`、`RemixBridge.java`、`RemixAPI.java`、受影响的数据类型以及所有模组调用处。`StructType.java` 的值和 API 版本常量必须与运行时匹配。结构类型与版本协商见[运行时与 Java API 变更](../AGENTS.md#runtime-and-java-api-changes)。
4. 在根目录执行 `.\tools\rtx.bat sdk packman --arch all` 恢复锁定的 SDK，再运行 `.\gradlew.bat compileNativeWin64 compileNativeArm64` 重建两种架构的桥。
5. 提交评审前先构建、执行 JVM 测试，再通过 `tools\rtx.bat launch` 验证原生库加载和实际渲染。编译与 JVM 测试不能单独证明 JNI 兼容性。发布的固定版本运行时必须实现头文件和 Java 接口公开的 API。

贡献与签署规则见[贡献指南](../CONTRIBUTING.zh-CN.md)，相关约束见[JNI 指引](../AGENTS.md#integrated-jni-wrapper)。

## 许可

此组件适用仓库的 Apache License 2.0。版权声明见[英文原文](README.md#license)，适用条款与署名以 [LICENSE](../LICENSE)、[NOTICE](../NOTICE) 和 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) 为准。
