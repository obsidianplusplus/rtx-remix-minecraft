# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""基准测试运行时通过 nvidia-smi 对 GPU 状态采样。

若设备离开 P0、发生降频或失去原有功耗调校，即使测试代码不变，同一场景也会变慢。
每轮轮询记录一次样本并标记基准测试状态，使清单可以反映录制窗口内的 GPU 表现。
启动前的空闲检查不足以判断负载状态，因为正常显卡在空闲时也会处于 P8。
"""

from __future__ import annotations

import os
import shutil
import time
from collections import Counter
from collections.abc import Callable, Iterable, Mapping
from pathlib import Path
from typing import Any

from . import util

QUERY_FIELDS = (
    "pstate",
    "clocks.gr",
    "clocks.max.gr",
    "power.draw",
    "power.limit",
    "temperature.gpu",
    "clocks_event_reasons.active",
)

# clocks_event_reasons.active 的各位取值，见 nvml.h 中的 nvmlClocksEventReason*。
EVENT_REASON_BITS = {
    0x1: "gpu_idle",
    0x2: "applications_clocks_setting",
    0x4: "sw_power_cap",
    0x8: "hw_slowdown",
    0x10: "sync_boost",
    0x20: "sw_thermal_slowdown",
    0x40: "hw_thermal_slowdown",
    0x80: "hw_power_brake_slowdown",
    0x100: "display_clock_setting",
}

# 这些原因表示 GPU 因温度或供电受限而无法保持目标频率。
# 刻意排除 sw_power_cap。路径追踪持续达到显卡的功率上限是预期行为，
# 正常运行时也会出现该标志。
SLOWDOWN_REASONS = ("hw_slowdown", "sw_thermal_slowdown", "hw_thermal_slowdown", "hw_power_brake_slowdown")

RECORDING_STATE = "RECORDING"
STARTUP_PHASE = "startup"
QUERY_TIMEOUT_SECONDS = 10


def nvidia_smi_path() -> str | None:
    found = shutil.which("nvidia-smi")
    if found:
        return found
    system32 = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "nvidia-smi.exe"
    return str(system32) if system32.exists() else None


def query_nvidia_smi(executable: str | None = None) -> str | None:
    """返回第一块 GPU 的一行 CSV 数据，nvidia-smi 不可用时返回 None。"""
    exe = executable or nvidia_smi_path()
    if not exe:
        return None
    try:
        result = util.run(
            [exe, f"--query-gpu={','.join(QUERY_FIELDS)}", "--format=csv,noheader,nounits"],
            capture=True,
            check=False,
            timeout=QUERY_TIMEOUT_SECONDS,
        )
    except OSError, RuntimeError:
        return None
    if result.returncode != 0:
        return None
    lines = [line for line in (result.stdout or "").splitlines() if line.strip()]
    return lines[0] if lines else None


def _number(text: str, cast: Callable[[str], Any]) -> Any:
    text = text.strip()
    # 显卡未提供的字段在 nvidia-smi 中显示为 [N/A] 或 [Not Supported]。
    if not text or text.startswith("["):
        return None
    try:
        return cast(text)
    except ValueError:
        return None


def parse_sample(line: str) -> dict | None:
    parts = [part.strip() for part in (line or "").strip().split(",")]
    if len(parts) != len(QUERY_FIELDS) or not parts[0].startswith("P"):
        return None
    try:
        reasons = int(parts[6], 16)
    except ValueError:
        return None
    return {
        "pstate": parts[0],
        "graphicsClockMhz": _number(parts[1], int),
        "maxGraphicsClockMhz": _number(parts[2], int),
        "powerDrawW": _number(parts[3], float),
        "powerLimitW": _number(parts[4], float),
        "temperatureC": _number(parts[5], int),
        "eventReasons": reasons,
    }


class Sampler:
    """每轮轮询采集一条 GPU 样本，附上基准测试状态。

    首次查询失败后，本次运行不再采样。缺少 nvidia-smi 的设备只需尝试一次。
    """

    def __init__(
        self,
        query: Callable[[], str | None] = query_nvidia_smi,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self._query = query
        self._clock = clock
        self.samples: list[dict] = []
        self.available = True

    def record(self, status: Mapping[str, Any] | None) -> dict | None:
        if not self.available:
            return None
        parsed = parse_sample(self._query() or "")
        if parsed is None:
            self.available = False
            return None
        parsed["t"] = round(self._clock(), 3)
        parsed["phase"] = str((status or {}).get("state") or STARTUP_PHASE)
        self.samples.append(parsed)
        return parsed

    def write(self, path: Path) -> Path | None:
        if not self.samples:
            return None
        util.write_json(path, {"schemaVersion": 1, "fields": list(QUERY_FIELDS), "samples": self.samples})
        return path


def _values(samples: list[Mapping[str, Any]], key: str) -> list[float]:
    return [sample[key] for sample in samples if isinstance(sample.get(key), int | float)]


def summarize(samples: Iterable[Mapping[str, Any]]) -> dict:
    """汇总录制期间各性能状态的占比、频率、功耗、温度和各类降频的占比。"""
    all_samples = list(samples)
    recording = [sample for sample in all_samples if sample.get("phase") == RECORDING_STATE]
    summary: dict[str, Any] = {"samples": len(all_samples), "recordingSamples": len(recording)}
    if not recording:
        return summary
    count = len(recording)
    pstates = Counter(str(sample.get("pstate") or "unknown") for sample in recording)
    summary["pstateShare"] = {state: round(n / count, 4) for state, n in sorted(pstates.items())}
    if clocks := _values(recording, "graphicsClockMhz"):
        summary["graphicsClockMhz"] = {
            "min": min(clocks),
            "avg": round(sum(clocks) / len(clocks), 2),
            "max": max(clocks),
        }
    if max_clocks := _values(recording, "maxGraphicsClockMhz"):
        summary["maxGraphicsClockMhz"] = max(max_clocks)
    if power := _values(recording, "powerDrawW"):
        summary["powerDrawW"] = {"avg": round(sum(power) / len(power), 2), "max": max(power)}
    if limits := _values(recording, "powerLimitW"):
        summary["powerLimitW"] = max(limits)
    if temps := _values(recording, "temperatureC"):
        summary["temperatureC"] = {"max": max(temps)}
    reasons = [int(sample.get("eventReasons") or 0) for sample in recording]
    summary["eventReasonShare"] = {
        name: round(sum(1 for mask in reasons if mask & bit) / count, 4)
        for bit, name in EVENT_REASON_BITS.items()
        if name != "gpu_idle"
    }
    return summary


def summarize_result_dir(result_dir: Path) -> dict:
    """合并 result_dir 下所有运行的 gpu_samples.json，无文件时返回空字典。"""
    per_run: dict[str, dict] = {}
    merged: list[Mapping[str, Any]] = []
    for path in sorted(result_dir.glob("run_*/gpu_samples.json")):
        try:
            doc = util.read_json(path)
        except OSError, ValueError:
            continue
        samples = doc.get("samples") if isinstance(doc, dict) else None
        if not isinstance(samples, list):
            continue
        per_run[path.parent.name] = summarize(samples)
        merged.extend(samples)
    if not per_run:
        return {}
    summary = summarize(merged)
    summary["perRun"] = per_run
    return summary
