# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""各分析工具共用的 JFR 解析函数。

通过 JDK 的 jfr 命令以 JSON 提取事件，再转换为适合后续分析的数据结构。
rtx_tools.profiler 中的工具都应导入此模块并使用其辅助函数，避免自行启动 jfr 子进程。
"""

import json
import locale
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path

# ---------------------------------------------------------------------------
# 查找 JFR 工具
# ---------------------------------------------------------------------------

_jfr_tool = None


def find_jfr_tool():
    """定位 JDK 提供的 jfr 命令行程序。"""
    global _jfr_tool
    if _jfr_tool:
        return _jfr_tool

    jfr = shutil.which("jfr")
    if jfr:
        _jfr_tool = jfr
        return jfr

    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = os.path.join(java_home, "bin", "jfr.exe" if os.name == "nt" else "jfr")
        if os.path.isfile(candidate):
            _jfr_tool = candidate
            return candidate

    if os.name == "nt":
        for base in (Path("C:/Program Files/Java"), Path("C:/Program Files (x86)/Java")):
            if base.is_dir():
                for d in sorted(base.glob("jdk-*"), reverse=True):
                    candidate = d / "bin" / "jfr.exe"
                    if candidate.is_file():
                        _jfr_tool = str(candidate)
                        return str(candidate)

    raise FileNotFoundError("Could not find 'jfr' CLI tool. Set JAVA_HOME or add JDK bin/ to PATH.")


# ---------------------------------------------------------------------------
# 底层 JFR 工具封装
# ---------------------------------------------------------------------------


def jfr_summary_text(jfr_path):
    """执行 jfr summary 并返回原始文本输出。"""
    tool = find_jfr_tool()
    r = subprocess.run(
        [tool, "summary", str(jfr_path)],
        capture_output=True,
        text=True,
        encoding=locale.getencoding(),
        errors="replace",
        timeout=30,
    )
    if r.returncode not in (0, -1):
        raise RuntimeError(f"jfr summary failed (rc={r.returncode}): {r.stderr}")
    return r.stdout + r.stderr


_event_cache: dict[tuple, list] = {}


def jfr_events(jfr_path, event_types=None):
    """执行 jfr print --json，返回事件字典列表。

    按 (path, event_types) 缓存结果，避免同一进程反复调用外部工具。
    jfr_path 指定 .jfr 文件路径，event_types 可选，用于筛选事件类型，例如 ["jdk.ExecutionSample"]。
    返回列表中的每个事件字典都包含 type 和 values。
    """
    key = (str(jfr_path), tuple(sorted(event_types)) if event_types else ())
    if key in _event_cache:
        return _event_cache[key]

    tool = find_jfr_tool()
    cmd = [tool, "print", "--json"]
    if event_types:
        cmd.extend(["--events", ",".join(event_types)])
    cmd.append(str(jfr_path))

    print(f"  [jfr] loading {', '.join(event_types) if event_types else 'all events'}...", file=sys.stderr)
    r = subprocess.run(cmd, capture_output=True, timeout=300)
    if r.returncode not in (0, -1):
        stderr = r.stderr.decode(locale.getencoding(), errors="replace").replace("\r\n", "\n").replace("\r", "\n")
        raise RuntimeError(f"jfr print failed (rc={r.returncode}): {stderr}")

    data = json.loads(r.stdout.decode("utf-8"))
    events = data.get("recording", {}).get("events", [])
    _event_cache[key] = events
    return events


# ---------------------------------------------------------------------------
# 事件读取方法
# ---------------------------------------------------------------------------


def thread_name(event):
    """从事件中提取 Java 线程名称。"""
    vals = event.get("values", {})
    for key in ("sampledThread", "eventThread"):
        t = vals.get(key)
        if isinstance(t, dict):
            return t.get("javaName") or t.get("osName") or "unknown"
    return "unknown"


def thread_id(event):
    """从事件中提取操作系统线程 ID。"""
    vals = event.get("values", {})
    for key in ("sampledThread", "eventThread"):
        t = vals.get(key)
        if isinstance(t, dict):
            return t.get("osThreadId", 0)
    return 0


def event_timestamp_ms(event):
    """提取事件的 startTime，转换为自 Unix 纪元起算的毫秒数。"""
    ts = event.get("values", {}).get("startTime", "")
    return parse_timestamp(ts)


def event_duration_ms(event):
    """提取事件持续时间，单位为毫秒。瞬时事件返回 0。"""
    d = event.get("values", {}).get("duration")
    if d is None:
        return 0.0
    return parse_iso_duration(d)


def stack_frames(event, simple=True):
    """按从栈顶开始的顺序提取便于阅读的栈帧字符串列表。

    event 为 jfr_events() 返回的一个事件字典。simple 为真时使用短类名，否则使用完整类名。
    返回的字符串形如 RemixRenderer.onFrameEnd:392。
    """
    st = event.get("values", {}).get("stackTrace")
    if not st:
        return []
    return [frame_str(f, simple=simple) for f in st.get("frames", [])]


def stack_frames_raw(event):
    """返回事件栈跟踪中的原始栈帧字典。"""
    st = event.get("values", {}).get("stackTrace")
    if not st:
        return []
    return st.get("frames", [])


# ---------------------------------------------------------------------------
# 栈帧格式化
# ---------------------------------------------------------------------------

_LAMBDA_RE = re.compile(r"\$\$Lambda[+/].*")
_INNER_ANON_RE = re.compile(r"\$\d+$")


def _resolve_type_name(raw_type):
    """从 JFR 方法类型字段中提取类名字符串。"""
    if isinstance(raw_type, dict):
        return raw_type.get("name", "?")
    if isinstance(raw_type, str):
        return raw_type
    return "?"


def _normalize_type(name, simple):
    """将以斜杠分隔的 JFR 类名转换为便于阅读的形式。"""
    name = name.replace("/", ".")
    name = _LAMBDA_RE.sub("$$Lambda", name)
    if simple:
        name = name.rsplit(".", 1)[-1]
        parts = name.split("$")
        if len(parts) > 2:
            name = "$".join(parts[:2])
    return name


def frame_str(frame, simple=True):
    """将栈帧字典格式化为 Class.method:line。"""
    method = frame.get("method", {})
    type_name = _normalize_type(_resolve_type_name(method.get("type", "?")), simple)
    method_name = method.get("name", "?")
    line = frame.get("lineNumber", -1)

    s = f"{type_name}.{method_name}"
    if line > 0:
        s += f":{line}"
    return s


# ---------------------------------------------------------------------------
# 解析辅助函数
# ---------------------------------------------------------------------------


def parse_iso_duration(s):
    """将 ISO 8601 时长转换为毫秒，例如 PT1.234S 为 1234.0，PT0.000015600S 为 0.0156。"""
    if not s or not isinstance(s, str):
        return 0.0
    m = re.match(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?", s)
    if not m:
        return 0.0
    h = int(m.group(1) or 0)
    mn = int(m.group(2) or 0)
    sec = float(m.group(3) or 0)
    return (h * 3600 + mn * 60 + sec) * 1000.0


def parse_timestamp(ts):
    """将 JFR 的 ISO 8601 时间戳转换为自 Unix 纪元起算的毫秒数。"""
    if not ts or not isinstance(ts, str):
        return 0.0
    clean = re.sub(r"(\.\d{6})\d*", r"\1", ts)
    clean = clean.replace("+00:00", "+0000").replace("Z", "+0000")
    for fmt in ("%Y-%m-%dT%H:%M:%S.%f%z", "%Y-%m-%dT%H:%M:%S%z"):
        try:
            dt = datetime.strptime(clean, fmt)
            return dt.timestamp() * 1000.0
        except ValueError:
            continue
    return 0.0


def parse_summary_events(summary_text):
    """解析 jfr summary 输出中的事件类型统计。

    返回按出现次数递减排序的 (event_type, count, size_bytes) 元组列表。
    """
    results = []
    in_events = False
    for line in summary_text.splitlines():
        if "Event Type" in line and "Count" in line:
            in_events = True
            continue
        if in_events and line.strip().startswith("="):
            continue
        if in_events and line.strip():
            parts = line.rsplit(None, 2)
            if len(parts) >= 3:
                try:
                    name = parts[0].strip()
                    count = int(parts[1].strip())
                    size = int(parts[2].strip())
                    results.append((name, count, size))
                except ValueError, IndexError:
                    continue
    results.sort(key=lambda x: x[1], reverse=True)
    return results


def parse_summary_meta(summary_text):
    """从 jfr summary 的文本输出提取录制元数据。"""
    meta = {}
    for line in summary_text.splitlines():
        if ":" in line:
            key, _, val = line.strip().partition(":")
            key = key.strip().lower()
            val = val.strip()
            if key in ("version", "chunks", "start", "duration"):
                meta[key] = val
    return meta


# ---------------------------------------------------------------------------
# 格式化辅助函数
# ---------------------------------------------------------------------------


def fmt_count(n):
    """为数字添加千位分隔符。"""
    return f"{n:,}"


def fmt_pct(value, total):
    """格式化为百分比字符串。"""
    if total == 0:
        return "  0.0%"
    return f"{value / total * 100:5.1f}%"


def fmt_bytes(n):
    """将字节数转换为便于阅读的容量表示。"""
    for unit in ("B", "KB", "MB", "GB"):
        if abs(n) < 1024:
            return f"{n:.1f} {unit}" if unit != "B" else f"{int(n)} B"
        n /= 1024
    return f"{n:.1f} TB"


def fmt_ms(ms):
    """将毫秒数转换为便于阅读的时长。None 表示该指标不适用。"""
    if ms is None:
        return "n/a"
    if ms < 0.01:
        return f"{ms * 1000:.1f}us"
    if ms < 1:
        return f"{ms * 1000:.0f}us"
    if ms < 1000:
        return f"{ms:.1f}ms"
    if ms < 60_000:
        return f"{ms / 1000:.2f}s"
    return f"{ms / 60_000:.1f}min"


def _delta_markers():
    encoding = getattr(sys.stdout, "encoding", None) or "utf-8"
    try:
        "▲▼".encode(encoding)
        return "▲", "▼"
    except UnicodeEncodeError:
        return "^", "v"
    except LookupError:
        return "^", "v"


def fmt_delta(before, after):
    """将前后两次测量的差异显示为带方向箭头的百分比，便于快速比较。

    示例值为 "+12.3%"、"-45.6%" 和 " 0.0%"。
    """
    if before == 0:
        if after == 0:
            return "     0%"
        return "   +inf"
    pct = (after - before) / before * 100
    up, down = _delta_markers()
    if pct > 0:
        return f"+{pct:5.1f}% {up}"
    if pct < 0:
        return f"{pct:5.1f}% {down}"
    return "  0.0%  "


def get_sampling_period_ms(jfr_path):
    """从 ActiveSetting 事件推断 ExecutionSample 的采样周期，无法推断时取默认值 10 毫秒。"""
    try:
        settings = jfr_events(jfr_path, ["jdk.ActiveSetting"])
        for ev in settings:
            vals = ev.get("values", {})
            name = vals.get("name", "")
            setting_for = vals.get("settingFor")
            if name == "period" and setting_for:
                ev_name = ""
                if isinstance(setting_for, dict):
                    ev_name = setting_for.get("type", "")
                elif isinstance(setting_for, str):
                    ev_name = setting_for
                if "ExecutionSample" in ev_name:
                    val = vals.get("value", "")
                    m = re.match(r"(\d+)\s*(ms|s|us|ns)", val)
                    if m:
                        num = float(m.group(1))
                        unit = m.group(2)
                        multipliers = {"ns": 0.000001, "us": 0.001, "ms": 1.0, "s": 1000.0}
                        return num * multipliers.get(unit, 1.0)
    except Exception:
        pass
    return 10.0


# ---------------------------------------------------------------------------
# 线程筛选
# ---------------------------------------------------------------------------


def compile_thread_filter(pattern):
    """将线程名筛选模式编译为正则表达式。"""
    if not pattern:
        return None
    return re.compile(pattern, re.IGNORECASE)


def matches_thread(event, thread_re):
    """检查事件所属的线程是否匹配筛选正则表达式。"""
    if thread_re is None:
        return True
    name = thread_name(event)
    return thread_re.search(name) is not None


# ---------------------------------------------------------------------------
# 时间窗口筛选
# ---------------------------------------------------------------------------


def parse_time_arg(time_str, reference_events=None):
    """将 --after 或 --before 的时间参数解析为自 Unix 纪元起算的毫秒数。

    time_str 为用户输入的时间。若采用 HH:MM、HH:MM:SS 或带小数秒的 HH:MM:SS.fff，
    根据 reference_events 列表中的第一个事件推断录制日期。完整的 ISO 8601 时间戳可直接解析。
    解析失败时返回 None。
    """
    if not time_str:
        return None

    if "T" in time_str:
        ms = parse_timestamp(time_str)
        return ms if ms > 0 else None

    ref_dt = None
    if reference_events:
        for ev in reference_events:
            ts = event_timestamp_ms(ev)
            if ts > 0:
                ref_dt = datetime.fromtimestamp(ts / 1000.0).astimezone()
                break

    parts = time_str.replace(".", ":").split(":")
    try:
        h = int(parts[0])
        m = int(parts[1]) if len(parts) > 1 else 0
        s = int(parts[2]) if len(parts) > 2 else 0
        us = int(parts[3]) * 1000 if len(parts) > 3 else 0
    except ValueError, IndexError:
        return None

    if ref_dt:
        dt = ref_dt.replace(hour=h, minute=m, second=s, microsecond=us)
    else:
        dt = datetime.now().replace(hour=h, minute=m, second=s, microsecond=us)
        dt = dt.astimezone()

    return dt.timestamp() * 1000.0


def filter_by_time(events, after_ms=None, before_ms=None):
    """筛选落在闭区间 [after_ms, before_ms] 内的事件。"""
    if after_ms is None and before_ms is None:
        return events
    result = []
    for ev in events:
        ts = event_timestamp_ms(ev)
        if ts <= 0:
            continue
        if after_ms and ts < after_ms:
            continue
        if before_ms and ts > before_ms:
            continue
        result.append(ev)
    return result


# ---------------------------------------------------------------------------
# JSON 输出辅助函数
# ---------------------------------------------------------------------------


def json_output(data, file=None):
    """将 data 以带缩进的 JSON 写入 file，默认输出到标准输出流。"""
    json.dump(data, file or sys.stdout, indent=2, default=str)
    print(file=file or sys.stdout)


# ---------------------------------------------------------------------------
# 通用 argparse 参数设置
# ---------------------------------------------------------------------------


def add_common_args(parser):
    """添加各分析工具共用的命令行选项。"""
    parser.add_argument("jfr_file", help="Path to the .jfr recording file")
    parser.add_argument(
        "--thread",
        "-t",
        default=None,
        help="Filter threads by regex pattern (e.g. 'main', 'Worker-Main-\\d+')",
    )
    parser.add_argument(
        "--fqn",
        action="store_true",
        help="Use fully qualified class names instead of simple names",
    )
    parser.add_argument(
        "--top",
        "-n",
        type=int,
        default=30,
        help="Number of top entries to show (default: 30)",
    )
    parser.add_argument(
        "--after",
        default=None,
        help="Only include events after this time (HH:MM, HH:MM:SS, or ISO-8601)",
    )
    parser.add_argument(
        "--before",
        default=None,
        help="Only include events before this time (HH:MM, HH:MM:SS, or ISO-8601)",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Output results as JSON for machine parsing",
    )


def apply_common_filters(events, args):
    """按通用参数中的线程和时间窗口条件筛选事件，返回筛选后的事件列表。"""
    thread_re = compile_thread_filter(getattr(args, "thread", None))
    events = [ev for ev in events if matches_thread(ev, thread_re)]

    after_ms = parse_time_arg(getattr(args, "after", None), reference_events=events)
    before_ms = parse_time_arg(getattr(args, "before", None), reference_events=events)
    events = filter_by_time(events, after_ms, before_ms)

    return events


def print_header(title):
    """打印分节标题栏。"""
    width = min(len(title), 100)
    print(f"\n{'=' * width}")
    print(title)
    print("=" * width)
