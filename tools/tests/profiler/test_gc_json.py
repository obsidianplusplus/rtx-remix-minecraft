# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""核对 JFR 垃圾回收分析输出的 JSON 结构与报告生成器兼容。"""

from rtx_tools.profiler.jfr_gc import _render_json


def _sample_gc_events():
    """构造包含回收原因、耗时及时间戳的元组列表，时间单位为毫秒。"""
    return [
        ("G1 Young Generation", 12.5, 1_000_000),
        ("G1 Young Generation", 8.3, 2_000_000),
        ("G1 Concurrent GC", 3.1, 3_000_000),
        ("G1 Young Generation", 25.0, 4_000_000),
    ]


def test_render_json_total_pause_ms():
    events = _sample_gc_events()
    result = _render_json(events, duration_sec=4.0)
    assert abs(result["totalPauseMs"] - 48.9) < 0.001


def test_render_json_pause_count_per_sec():
    events = _sample_gc_events()
    result = _render_json(events, duration_sec=4.0)
    # 四秒内四次事件，平均每秒一次。
    assert abs(result["pauseCountPerSec"] - 1.0) < 0.001


def test_render_json_p99_pause_ms():
    events = _sample_gc_events()
    result = _render_json(events, duration_sec=4.0)
    # 四个排序后的耗时为 3.1、8.3、12.5、25.0，第 99 百分位取最大值。
    assert result["p99PauseMs"] == 25.0


def test_render_json_events_list():
    events = _sample_gc_events()
    result = _render_json(events, duration_sec=4.0)
    assert result["events"] == [
        {"cause": "G1 Young Generation", "durationMs": 12.5},
        {"cause": "G1 Young Generation", "durationMs": 8.3},
        {"cause": "G1 Concurrent GC", "durationMs": 3.1},
        {"cause": "G1 Young Generation", "durationMs": 25.0},
    ]


def test_render_json_empty_events():
    result = _render_json([], duration_sec=1.0)
    assert result["pauseCountPerSec"] == 0.0
    assert result["p99PauseMs"] == 0.0
    assert result["totalPauseMs"] == 0.0
    assert result["events"] == []


def test_render_json_zero_duration_no_crash():
    result = _render_json(_sample_gc_events(), duration_sec=0.0)
    assert result["pauseCountPerSec"] == 0.0
