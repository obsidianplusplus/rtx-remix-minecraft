# JFR 与 Tracy 性能分析

[English](PROFILING.md) · **简体中文**

工具可在终端输出表格，也可用 `--json` 提供结构化结果。以下从仓库根目录执行。分析重点是定位帧尖峰、资源分配和原生等待，先确定录制有效，再解释数据。

## 前置条件

使用 Python 3.15 或以上、uv 0.13 或以上，以及带 `jfr` 命令的 JDK 21。设置 `JAVA_HOME` 或 PATH。基准与分析工具共用 `tools/pyproject.toml`、`tools/uv.lock` 和 `tools/.venv/`。

```bash
uv sync --project tools
```

```bash
uv run --project tools python --version   # 3.15+
jfr --version      # 应输出 JDK 版本
```

Python 虚拟环境不能整体搬迁。仓库移动后，入口若仍指旧位置，可重建忽略的 `tools/.venv/` 并重新同步。大部分直接检查工具只用标准库，测试使用锁定的开发依赖。

性能 JSON、Tracy CSV、Python 辅助 JSON 和 `jfr print --json` 均按 UTF-8 严格解码。结构化输入不能用替换字符掩盖非法字节。Windows 原生进程控制台和重定向文本可能使用不同代码页。

## 开启 JFR

在启动器的 JVM 参数中加入以下一行。保留[常规调优参数](../../docs/TUNING.zh-CN.md#jvm-参数)，采集参数只在分析时开启。

```
-XX:StartFlightRecording=filename=profile.jfr,settings=profile,dumponexit=true
```

需要更深调用栈时增加下列选项。

```text
-XX:FlightRecorderOptions=stackdepth=256
```

`settings=profile` 采样 CPU、分配、GC、锁、I/O 和线程活动。该示例在 JVM 退出时写 `profile.jfr`，也能运行中用 `jcmd <pid> JFR.dump` 导出。

### 并存客户端时手动采集

**基准运行器会清理整机 Java 与 Tracy 采集进程。** 共享机器如需避免该行为，先暂存兼容的运行时和素材，再从仓库根目录开两个命令提示符。并行客户端仍会争用 CPU 与 GPU，不适合做严格基准对照。

先获取与运行时匹配的 Tracy 工具。只做 JFR 时可省略 Tracy 采集，仍需准备输出目录。

```batch
tools\rtx.bat sdk tracy-tools
```

```batch
if not exist build\captures mkdir build\captures
tools\tracy-tools\capture\capture.exe -o "%CD%\build\captures\session.tracy" -f -s 600
```

在另一个终端启动游戏前，把下列参数放到忽略的 `tools/config.local.json`。Tracy 先启动才能接收排队的初始化区域，600 秒只是采集上限示例。

```json
{
    "launch": {
        "jvmArgs": [
            "-Drtxremix.profile.javaPhases=true",
            "-Drtxremix.profile.tracyJavaMaxDepth=6",
            "-XX:FlightRecorderOptions=stackdepth=256",
            "-XX:StartFlightRecording=name=rtx-benchmark,settings=profile,disk=true,dumponexit=false,maxsize=0"
        ]
    }
}
```

```batch
tools\rtx.bat launch
```

这里的录制名为 `rtx-benchmark`，关闭游戏时不会自动导出。确认 PID 后，在退出游戏前执行以下命令。

```batch
jcmd <pid> JFR.dump name=rtx-benchmark "filename=%CD%\build\captures\session.jfr"
```

如果游戏启动时没有开启 JFR，可以用该进程 JDK 的 `jcmd` 附加。

```batch
jcmd <pid> JFR.start name=manual settings=profile
jcmd <pid> JFR.dump name=manual "filename=%CD%\build\captures\manual.jfr"
```

运行中附加无法补启初始化时读取的阶段采集。手动记录阶段事件需提前启用 `-Drtxremix.profile.javaPhases=true`。录制完从本地配置中移走采集参数，它们会影响此检出的每一次启动，包括自己也会启动录制的基准。

## 快速分析

```bash
# 开启 JFR 游玩并退出
# 查看总览
uv run --project tools python -m rtx_tools.profiler.jfr_summary profile.jfr

# 根据总览进一步检查热点、分配和堆
uv run --project tools python -m rtx_tools.profiler.jfr_hotspots profile.jfr -t "^Render thread$"
uv run --project tools python -m rtx_tools.profiler.jfr_alloc profile.jfr --by size --stacks
uv run --project tools python -m rtx_tools.profiler.jfr_gc profile.jfr --heap --rss
```

基准用 `minecraft.JavaPhase` 记录渲染阶段。大部分阶段同时镜像为 Tracy 区域，跨越已有区域或包围整帧的区间只记录到 JFR。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_phase_summary profile.jfr -t "^Render thread$|^main$"
uv run --project tools python -m rtx_tools.profiler.jfr_phase_hotspots profile.jfr --phase "Chunk.Gen" --mode both
```

定位最慢帧和 1% 低帧率时，使用同一轮的帧时间与 JFR。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_worst_frames --benchmark tools/results/<run>/run_1/benchmark.json --jfr tools/results/<run>/run_1/profile.jfr
```

客户端任务事件可单独查看。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type minecraft.ClientTaskDrain
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type minecraft.ClientTask
```

将 JFR、`run_N/profile.tracy` 和同目录采集日志配对。追踪文件很小或 CSV 稀疏时，先确认采集本身是否完整。

## 阅读基准记录

### 客户端任务

`MinecraftClient.render.runTasks` 阶段排空客户端执行队列。`minecraft.ClientTaskDrain` 记录帧号、总任务数、慢任务数、排空耗时、任务耗时总和、开始/结束/峰值队列深度及最慢任务名称和时长。达到 `rtxremix.profile.clientTaskSlowThresholdNs` 的任务还会产生 `minecraft.ClientTask`，当前阈值为 500000 纳秒。启用 Java 阶段时默认打开，可用 `-Drtxremix.profile.clientTasks=false` 关闭。

事件在任务结束后提交，栈通常指向队列排空地点。先查 `taskName` 再用 `jfr_phase_hotspots --phase "MinecraftClient.render.runTasks"` 查 CPU 和分配。网络线程转交的包处理可能先于区段重建尖峰。统计超过某阈值的排空前后 N 帧内有多少尖峰时，同时报告这些窗口占全部帧的比例，避免大窗口造成假相关。结果在 `jfr.clientTasks` 和 `jfr_worst_frames` 中。

### 定位尖峰

先读 `jfr_worst_frames` 的映射警告。工具在录制窗口内排列 `renderAndSubmitFrame`，与 `benchmark.json` 的实测帧对齐，再按 `frameIndex` 关联阶段和账本。缺失或数量不匹配会导致对齐不完整。用 `minecraft.Benchmark.SessionMarker` 确定测量边界。

手动录制没有基准标记，直接检查 `frameIndex`、`entityCount`、`meshCreates`、`budgetHit` 等原始字段。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type minecraft.JavaPhase --json
```

`jfr_phase_summary` 按墙钟过滤，最大值可能包含进入世界和预热。用 `--after`、`--before` 选同一窗口。高频采样行也可能在等待。比较有无 `warmupLap` 的记录，消失的成本可能属于首次访问，保留下来的地形发布和网格尖峰还需按帧分析。

### 垃圾回收和卡顿

停顿总和很小也可能有并发回收开销。`jfr_gc`、`jfr_summary`、`jfr_timeline --gc` 与 `jfr_compare --mode gc` 侧重停顿和回收事件，并未覆盖全部并发工作。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type jdk.GCPhaseConcurrent
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type jdk.GCPhaseConcurrent --field "name=Concurrent Mark From Roots"
```

`--field` 精确匹配整个字段。JDK 21 的并发阶段包括 `Concurrent Mark From Roots` 和 `Concurrent Rebuild Remembered Sets and Scrub Regions`。年轻代或混合回收的暂停事件都可能名为 GC Pause，要区分混合回收需查看更具体的事件。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type jdk.GarbageCollection --field name=G1New --json
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type jdk.G1GarbageCollection --field type=Mixed --json
```

将 JSON 事件区间与帧时间对齐，比较并发阶段或混合回收内外每帧的卡顿率和严重程度。调整堆大小会改变回收频率与重叠时间，不能由此直接推断重叠帧的工作更快。一起衡量总分配、渲染线程分配与引用遍历、并发阶段时长和尾部帧时间。

### 帧内时间归因

JFR 把 `RemixBridge.submit` 视为原生自身时间，无法区分 CPU 工作和 Vulkan 或互操作等待。`RemixRenderer` 的 Submit 不包括之后的呈现和复制，需要原生 Tracy 区域补充。`AtmosphericSkyGenerator.consumeCompletedReadback` 通过 `glClientWaitSync(..., 0, 0L)` 轮询旧栅栏，较长的 `Sky.ProceduralGeneration.Readback` 可能是调用点承担的驱动同步。

Tracy 的 CPU 使用率是整机统计。`jdk.CPULoad` 的 `machineTotal - (jvmUser + jvmSystem)` 可估计其他进程用量。不要拿含启动阶段的整段平均替代测量窗口。

```bash
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type minecraft.Benchmark.SessionMarker
uv run --project tools python -m rtx_tools.profiler.jfr_events profile.jfr --type jdk.CPULoad --after <start-time> --before <end-time>
```

按标记时间和同机空闲环境对照。高开销分析留到基准退出后，避免污染下一组测试。

### 内存计数

原生开发菜单的 Video Memory Usage 统计设备本地堆预算与占用，在 Windows 上可能包含 OpenGL 驱动分配。运行时内存分析器只跟踪自身管理的资源。堆上涨而跟踪值平稳时，核对运行时的 `dxvk_imgui.cpp`、`dxvk_memory_tracker.cpp` 及其他来源。Java RSS 需独立判断，用 `jfr_gc --heap --rss`，必要时在测量之外有控制地运行 `jcmd <pid> GC.run`，区分存活集和已提交内存。

## Tracy 兼容性与完整性

`benchmark/tracy.py` 将 `TRACY_VERSION` 锁定到 0.8、协议 55。x64 的 capture 与 csvexport 位于 `tools/tracy-tools/`，ARM64 使用模拟运行。版本要匹配运行时内置客户端，桌面查看器最好也用同一发行版。较新版本可能不支持旧文件，转换工具也有输入范围限制。更新运行时客户端时同步更新工具锁定。

默认运行使用 release 运行时并只录 JFR。需要原生追踪时传 `--sdk-variant tracy`，使用本地插桩 SDK 或配置的 `sdk.tracyRemote`。先核对[场景、包和画质配置](../README.zh-CN.md#配置)。

若只有启动帧或文件异常小，先查 `profile.tracy.out.log`。

- `Invalid order of zone begin and end events` 提示区域嵌套错误或采集附加太晚。先启动采集，Java 子区域应在父区域内结束。
- 原生区域显示 `???` 或系统事件占据大量空间时检查 `TRACY_NO_SYSTEM_TRACING`，提升权限后 ETW 事件可能淹没有用信息。
- Java 名称或 `src_file` 为 `???`、导出器访问异常或一次性动态名称过多时，检查源位置索引。当前有符号 16 位上限为 32767 个不同名称。`begin`、`beginTracyOnly`、`markTracyZone` 使用有限的稳定名称，把坐标、数量和时长放入 JFR 字段。

导出失败可能没有 `profile.csv`，`tracy.health.valid=false` 且 `tracy.zones` 为空，但其他帧指标和 JFR 仍有效。比较前先检查警告。默认 `runner.export_tracy_csv` 请求制表符分隔的 CPU 区域聚合，总计没有时间戳。逐次事件可用以下方式导出。

```batch
tools\rtx.bat sdk tracy-tools
tools\tracy-tools\csvexport\csvexport.exe -u -s "\t" -f <zone-name> <capture.tracy>
```

省略 `-f` 可导出全部区域。`tracy_analyze` 支持两种格式。CPU CSV 没有 GPU 时间，`tracy.gpu` 为空不代表 GPU 空闲。需要 GPU 信息时用兼容版本打开原始追踪文件。

## 工具速查

从根目录执行 `uv run --project tools python -m rtx_tools.profiler.<模块>` 再跟参数。从 `tools/` 执行可省略 `--project tools`，不要直接运行源文件。

| 模块 | 用途 | 主要参数 |
| --- | --- | --- |
| `jfr_summary` | 概览、事件、线程、分配、堆、GC 与锁 | `--threads`, `--json` |
| `jfr_hotspots` | 方法自身和总 CPU 时间、阻塞时间 | `-t`, `--mode self\|total`, `--wall`, `--group package` |
| `jfr_alloc` | 按次数或大小分析分配位置与类 | `--by count\|size`, `--top-classes`, `--stacks`, `--class` |
| `jfr_stacks` | 调用树、折叠栈和自底向上视图 | `--format tree\|collapsed\|bottom-up`, `--filter`, `--depth` |
| `jfr_timeline` | 按时间桶显示 CPU 采样及 GC | `--interval`, `--gc` |
| `jfr_window` | 指定墙钟区间深入分析 | `--after HH:MM`, `--before HH:MM` |
| `jfr_gc` | 堆变化、RSS、停顿、存活对象、线程分配排行 | `--heap`, `--rss`, `--gc`, `--retained`, `--thread-alloc` |
| `jfr_threads` | 线程清单、CPU、停滞和挂起 | `--cpu-load`, `--detect-stuck`, `--parks` |
| `jfr_locks` | 锁竞争、读写锁和监视器排行 | `--min-duration`, `--stacks` |
| `jfr_io` | 按时间或字节统计文件和套接字 I/O | `--type file\|socket`, `--by duration\|bytes`, `--slow` |
| `jfr_compare` | 两次录制的分配、CPU 与 GC 差异 | `--mode alloc\|cpu\|gc\|all` |
| `jfr_flame` | 导出火焰图用折叠栈 | `--mode cpu\|alloc\|lock`, `--include-thread` |
| `jfr_events` | 列出并查看原始事件 | `--list-types`, `--type`, `--field` |
| `jfr_phase_summary` | 汇总 Java 渲染阶段事件 | `--phase`, `-t`, `--json` |
| `jfr_phase_hotspots` | 指定阶段内的 CPU 和分配热点 | `--phase`, `--mode cpu\|alloc\|both`, `--by size\|count` |
| `jfr_worst_frames` | 关联最慢帧和各阶段 | `--benchmark`, `--jfr`, `--phase-count` |
| `tracy_analyze` | 分析原生 Tracy CSV | `--min-ms`, `--json` |
| `generate_profile_data` | 生成单轮 profile-data.json，包括客户端任务 | `--benchmark`, `--jfr`, `--tracy`, `--out` |
| `aggregate_profile_data` | 合并各轮数据到 aggregate.json | `--input-dir`, `--out` |

`-t` 或 `--thread` 使用不区分大小写的正则，`-n` 或 `--top` 默认 30。`--after` 和 `--before` 可使用 HH:MM、HH:MM:SS 或 ISO-8601。`--fqn` 显示完整类名，`--json` 输出机器可读数据。

## 如何选工具

- 查看概况　`jfr_summary`
- 帧率低　`jfr_hotspots -t "^Render"`，再用 `jfr_stacks --format bottom-up`
- 内存分配多　`jfr_alloc --by size --stacks`
- 怀疑泄漏　`jfr_gc --heap --rss`
- 线程卡住　`jfr_threads --detect-stuck`
- 锁竞争　`jfr_locks --stacks`
- 比较优化前后　`jfr_compare before.jfr after.jfr`
- 查指定时刻　`jfr_window --after 15:50 --before 15:52`
- CPU 时间变化　`jfr_timeline --interval 500 --gc`
- 生成火焰图　`jfr_flame > stacks.folded`，再用 `flamegraph.pl`
- 列事件类型　`jfr_events --list-types`
- 渲染线程阶段耗时　`jfr_phase_summary -t "^Render thread$|^main$"`
- 实体阶段的分配　`jfr_phase_hotspots --phase "Entities" --mode both`
- 查 1% 低帧率　`jfr_worst_frames --benchmark benchmark.json --jfr profile.jfr`
- 并发标记与卡顿　`jfr_events --type jdk.GCPhaseConcurrent --field "name=Concurrent Mark From Roots"`
- 混合回收与卡顿　`jfr_events --type jdk.G1GarbageCollection --field type=Mixed --json`
- 原生瓶颈　`tracy_analyze inclusive.csv selftime.csv`

## 输出和工具结构

结果写标准输出，进度和错误写标准错误。退出码 0 表示成功，1 表示过滤后无数据，2 表示错误。时间按微秒、毫秒、秒或分钟自动缩放，大小按 B、KB、MB、GB 自动缩放。

模块通过包内 `.jfr_parse` 共用命令调用和事件读取，用 `argparse` 处理选项。打包的数据结构定义通过 `importlib.resources` 读取，不能依赖检出路径。

```python
import json
from importlib.resources import files

schema = json.loads(files("rtx_tools.profiler").joinpath("profile-schema.json").read_text())
```

运行专项测试后，发布前还要在仓库根目录执行 `tools\rtx.bat check --tests`。

```bash
uv run --project tools python -m pytest tools/tests/profiler
```

## 协助分析时提供的信息

- **一般性能问题**　提供录制文件和关注的时间段，先看概况，再要求分析渲染线程 CPU、分配、GC 和阻塞证据。
- **优化前后**　提供两个文件、变更描述、相同场景和可比较的测量区间，同时报告帧尾部、分配和误差范围。
- **内存增长**　提供增长持续时间、堆与 RSS 趋势、频繁分配类和回收后仍存活的对象。先排除缓存或已提交容量的变化。
