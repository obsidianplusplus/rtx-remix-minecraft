#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""汇总 ProfileScope 发出的 minecraft.JavaPhase 事件。

调用示例
  python -m rtx_tools.profiler.jfr_phase_summary profile.jfr -t "^main$"
  python -m rtx_tools.profiler.jfr_phase_summary profile.jfr --phase "Chunk|Entity" --json
"""

import argparse
import re
import sys
from collections import defaultdict

from .jfr_parse import (
    apply_common_filters,
    event_duration_ms,
    fmt_count,
    fmt_ms,
    jfr_events,
    json_output,
    print_header,
    thread_name,
)

EVENT_TYPE = "minecraft.JavaPhase"
NUMERIC_FIELDS = (
    "entityCount",
    "layerCount",
    "boneCount",
    "drawCalls",
    "meshCreates",
    "captureCount",
    "surfaceCount",
    "dirtyLeaves",
    "installCount",
    "meshCategory",
    "vertexCount",
    "blockCount",
    "fluidCount",
    "bytes",
    "collisionChecks",
    "collisionSkips",
    "collisionNanos",
    "visibleChunkCount",
    "scannedChunkCount",
    "blockEntityChunkCount",
    "blockEntityCount",
    "noCullBlockEntityCount",
    "blockBreakingCount",
    "renderLayerCalls",
    "renderLayerSkips",
)


def percentile(values, pct):
    if not values:
        return 0.0
    if len(values) == 1:
        return values[0]
    pos = (len(values) - 1) * pct
    lo = int(pos)
    hi = min(lo + 1, len(values) - 1)
    frac = pos - lo
    return values[lo] * (1.0 - frac) + values[hi] * frac


# 线程池中的线程仅编号不同，汇总时合并编号。
# 否则同一阶段会按工作线程各占一行，统计结果难以阅读。
_POOL_ORDINAL_RE = re.compile(r"^(Worker-Main-|RTX Remix mesh builder |ForkJoinPool[^-]*-worker-|pool-\d+-thread-)\d+$")


def canonical_thread(event):
    """合并线程名中的线程池序号，使同一线程池只占一行。"""
    name = thread_name(event)
    match = _POOL_ORDINAL_RE.match(name)
    return match.group(1) + "*" if match else name


def summarize(events):
    buckets = defaultdict(list)
    for ev in events:
        phase = ev.get("values", {}).get("phase", "(unknown)")
        # 同时按线程和阶段索引。原先在多个线程执行的同一阶段会合并为一行，
        # 并标注为最先发出事件的线程，
        # 导致其他线程的工作被误计为渲染线程开销。
        buckets[(phase, canonical_thread(ev))].append(ev)

    rows = []
    for (phase, thread), phase_events in buckets.items():
        durations = sorted(event_duration_ms(ev) for ev in phase_events)
        total = sum(durations)
        frames = {
            ev.get("values", {}).get("frameIndex")
            for ev in phase_events
            if ev.get("values", {}).get("frameIndex", -1) >= 0
        }
        # 渲染线程之外的工作使用 frameIndex = -1。若在此回退到事件计数，
        # perFrameMs 就会等于 avgMs，使后台偶尔运行几次的长任务
        # 看起来像每帧都有巨大的开销。
        # 这些行没有合理的逐帧指标，因此不显示逐帧耗时。
        frame_count = len(frames)
        metrics = {}
        for field in NUMERIC_FIELDS:
            vals = [ev.get("values", {}).get(field) for ev in phase_events if ev.get("values", {}).get(field, -1) >= 0]
            if vals:
                metrics[field] = {
                    "avg": sum(vals) / len(vals),
                    "max": max(vals),
                    "count": len(vals),
                }
        budget_hits = sum(1 for ev in phase_events if ev.get("values", {}).get("budgetHit"))
        if budget_hits:
            metrics["budgetHit"] = {"count": budget_hits}

        rows.append(
            {
                "phase": phase,
                "count": len(phase_events),
                "frames": frame_count,
                "totalMs": total,
                "perFrameMs": total / frame_count if frame_count else None,
                "avgMs": total / len(durations) if durations else 0.0,
                "p50Ms": percentile(durations, 0.50),
                "p95Ms": percentile(durations, 0.95),
                "p99Ms": percentile(durations, 0.99),
                "maxMs": durations[-1] if durations else 0.0,
                "thread": thread,
                "metrics": metrics,
            }
        )
    return sorted(rows, key=lambda r: r["totalMs"], reverse=True)


def metric_hint(row):
    metrics = row.get("metrics", {})
    hints = []
    for key in (
        "drawCalls",
        "entityCount",
        "blockEntityCount",
        "visibleChunkCount",
        "scannedChunkCount",
        "blockEntityChunkCount",
        "captureCount",
        "dirtyLeaves",
        "installCount",
        "vertexCount",
        "renderLayerCalls",
        "renderLayerSkips",
        "collisionChecks",
        "collisionSkips",
        "collisionNanos",
        "bytes",
    ):
        if key in metrics:
            value = metrics[key]["avg"]
            if key == "collisionNanos":
                hints.append(f"collisionMs avg={value / 1_000_000.0:.2f}")
            else:
                hints.append(f"{key} avg={value:.0f}")
    if "budgetHit" in metrics:
        hints.append(f"budgetHit={metrics['budgetHit']['count']}")
    return ", ".join(hints[:4])


def run(args):
    events = jfr_events(args.jfr_file, [EVENT_TYPE])
    events = apply_common_filters(events, args)

    if args.phase:
        phase_re = re.compile(args.phase, re.IGNORECASE)
        events = [ev for ev in events if phase_re.search(ev.get("values", {}).get("phase", ""))]

    if not events:
        print("No minecraft.JavaPhase events matched.", file=sys.stderr)
        sys.exit(1)

    rows = summarize(events)

    if args.json:
        json_output(rows[: args.top])
        return

    print_header(f"Java Phase Summary ({fmt_count(len(events))} events)")
    print(
        f"\n{'#':>3}  {'Phase':<30}  {'Count':>8}  {'/Frame':>9}  "
        f"{'Avg':>9}  {'p95':>9}  {'p99':>9}  {'Max':>9}  Signals"
    )
    print(f"{'':>3}  {'':-<30}  {'':->8}  {'':->9}  {'':->9}  {'':->9}  {'':->9}  {'':->9}  {'':-<32}")
    for i, row in enumerate(rows[: args.top], 1):
        print(
            f"{i:>3}  {row['phase']:<30.30}  {fmt_count(row['count']):>8}  "
            f"{fmt_ms(row['perFrameMs']):>9}  {fmt_ms(row['avgMs']):>9}  "
            f"{fmt_ms(row['p95Ms']):>9}  {fmt_ms(row['p99Ms']):>9}  "
            f"{fmt_ms(row['maxMs']):>9}  {metric_hint(row)}"
        )
    print()


def main():
    parser = argparse.ArgumentParser(description="Summarize RTX Remix Java phase JFR events.")
    parser.add_argument("jfr_file", help="Path to the .jfr recording file")
    parser.add_argument("--thread", "-t", default=None, help="Filter threads by regex")
    parser.add_argument("--phase", default=None, help="Filter phase names by regex")
    parser.add_argument("--top", "-n", type=int, default=30, help="Number of phases to show")
    parser.add_argument("--after", default=None, help="Only events after this time")
    parser.add_argument("--before", default=None, help="Only events before this time")
    parser.add_argument("--json", action="store_true", help="Output as JSON")
    run(parser.parse_args())


if __name__ == "__main__":
    main()
