/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.profiling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 轻量级逐帧计时与计数，汇总各渲染阶段的耗时及处理量。 */
public class PerformanceTimer {

    private static final Logger LOGGER = LoggerFactory.getLogger(PerformanceTimer.class);

    private static final int REPORT_INTERVAL = 300;
    private static final int MAX_SECTIONS = 32;
    private static final int MAX_COUNTERS = 96;
    private static final String FRAME_PLOT_NAME = "Java.Frame.ms";
    private static final ProfileScopeHandle NOOP_PROFILE_SCOPE =
            new ProfileScopeHandle() {
                @Override public void close() { }
            };
    private static final ProfileSink NOOP_PROFILE_SINK = new ProfileSink() {
        @Override public boolean isEnabled() { return false; }
        @Override public void plot(String name, double value) { }
    };
    private static volatile ProfileSink profileSink = NOOP_PROFILE_SINK;

    // 计时区间。
    private final String[] sectionNames = new String[MAX_SECTIONS];
    private final String[] sectionPlotNames = new String[MAX_SECTIONS];
    private final long[] sectionTotalNanos = new long[MAX_SECTIONS];
    private final long[] sectionMinNanos = new long[MAX_SECTIONS];
    private final long[] sectionMaxNanos = new long[MAX_SECTIONS];
    private final long[] sectionStartNanos = new long[MAX_SECTIONS];
    private int sectionCount = 0;

    // 每帧累计并定期汇报的计数器。
    private final String[] counterNames = new String[MAX_COUNTERS];
    private final String[] counterPlotNames = new String[MAX_COUNTERS];
    private final long[] counterFrameValue = new long[MAX_COUNTERS];
    private final long[] counterTotal = new long[MAX_COUNTERS];
    private final long[] counterMin = new long[MAX_COUNTERS];
    private final long[] counterMax = new long[MAX_COUNTERS];
    private int counterCount = 0;

    private int frameCount = 0;
    private long frameTotalNanos = 0;
    private long frameMinNanos = Long.MAX_VALUE;
    private long frameMaxNanos = 0;
    private long frameStartNanos = 0;

    private boolean benchmarkMode = false;

    // 仅在本帧统计周期内有效的快照数据。
    private final long[] sectionLastNanos = new long[MAX_SECTIONS];
    private final long[] counterLastValue = new long[MAX_COUNTERS];

    public int registerSection(String name) {
        if (sectionCount >= MAX_SECTIONS) {
            LOGGER.warn("Too many perf sections, ignoring: {}", name);
            return -1;
        }
        int idx = sectionCount++;
        sectionNames[idx] = name;
        sectionPlotNames[idx] = "Java.Section." + name + ".ms";
        sectionMinNanos[idx] = Long.MAX_VALUE;
        return idx;
    }

    /** 注册具名的逐帧计数器，只需在初始化时执行一次。 */
    public int registerCounter(String name) {
        if (counterCount >= MAX_COUNTERS) {
            LOGGER.warn("Too many perf counters, ignoring: {}", name);
            return -1;
        }
        int idx = counterCount++;
        counterNames[idx] = name;
        counterPlotNames[idx] = "Java.Counter." + name;
        counterMin[idx] = Long.MAX_VALUE;
        return idx;
    }

    public void beginFrame() {
        frameStartNanos = System.nanoTime();
        for (int i = 0; i < counterCount; i++) {
            counterFrameValue[i] = 0;
        }
        for (int i = 0; i < sectionCount; i++) {
            sectionLastNanos[i] = 0;
        }
    }

    public void endFrame() {
        long elapsed = System.nanoTime() - frameStartNanos;
        frameTotalNanos += elapsed;
        frameMinNanos = Math.min(frameMinNanos, elapsed);
        frameMaxNanos = Math.max(frameMaxNanos, elapsed);

        for (int i = 0; i < counterCount; i++) {
            long v = counterFrameValue[i];
            counterLastValue[i] = v;
            counterTotal[i] += v;
            counterMin[i] = Math.min(counterMin[i], v);
            counterMax[i] = Math.max(counterMax[i], v);
        }

        emitProfilePlots(elapsed);

        frameCount++;
        if (!benchmarkMode && frameCount >= REPORT_INTERVAL) {
            logReport();
            reset();
        }
    }

    public void begin(int sectionIdx) {
        if (sectionIdx < 0) return;
        sectionStartNanos[sectionIdx] = System.nanoTime();
    }

    public void end(int sectionIdx) {
        if (sectionIdx < 0) return;
        long elapsed = System.nanoTime() - sectionStartNanos[sectionIdx];
        sectionLastNanos[sectionIdx] = elapsed;
        sectionTotalNanos[sectionIdx] += elapsed;
        sectionMinNanos[sectionIdx] = Math.min(sectionMinNanos[sectionIdx], elapsed);
        sectionMaxNanos[sectionIdx] = Math.max(sectionMaxNanos[sectionIdx], elapsed);
    }

    /** 直接写入预先测量的区间耗时，覆盖该区间先前的值。 */
    public void injectNanos(int sectionIdx, long nanos) {
        if (sectionIdx < 0) return;
        sectionLastNanos[sectionIdx] = nanos;
        sectionTotalNanos[sectionIdx] += nanos;
        sectionMinNanos[sectionIdx] = Math.min(sectionMinNanos[sectionIdx], nanos);
        sectionMaxNanos[sectionIdx] = Math.max(sectionMaxNanos[sectionIdx], nanos);
    }

    /** 为逐帧计数器累加增量，进入下一帧时清零。 */
    public void count(int counterIdx, long delta) {
        if (counterIdx < 0) return;
        counterFrameValue[counterIdx] += delta;
    }

    private void emitProfilePlots(long frameNanos) {
        ProfileSink sink = profileSink;
        if (!sink.isEnabled()) return;

        // 注册时一次性构造图表名称，避免统计路径中重复拼接。
        sink.plot(FRAME_PLOT_NAME, frameNanos / 1_000_000.0);
        for (int i = 0; i < sectionCount; i++) {
            sink.plot(sectionPlotNames[i], sectionLastNanos[i] / 1_000_000.0);
        }
        for (int i = 0; i < counterCount; i++) {
            sink.plot(counterPlotNames[i], counterLastValue[i]);
        }
    }

    public static void setProfileSink(ProfileSink sink) {
        profileSink = sink == null ? NOOP_PROFILE_SINK : sink;
    }

    public static void plot(String name, double value) {
        ProfileSink sink = profileSink;
        if (sink.isEnabled()) {
            sink.plot(name, value);
        }
    }

    /** 按需开启宿主分析区间，保持共享模块与具体分析后端解耦。 */
    public static ProfileScopeHandle beginProfileScope(String name) {
        ProfileScopeHandle scope = profileSink.begin(name);
        return scope == null ? NOOP_PROFILE_SCOPE : scope;
    }

    private void logReport() {
        if (frameCount == 0) return;

        double avgFrameMs = (frameTotalNanos / (double) frameCount) / 1_000_000.0;
        double minFrameMs = frameMinNanos / 1_000_000.0;
        double maxFrameMs = frameMaxNanos / 1_000_000.0;
        double fps = 1000.0 / avgFrameMs;

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("\n=== Performance Report (%d frames) ===\n", frameCount));
        sb.append(String.format("  Frame total:  avg=%.2fms  min=%.2fms  max=%.2fms  (~%.0f fps)\n",
            avgFrameMs, minFrameMs, maxFrameMs, fps));

        for (int i = 0; i < sectionCount; i++) {
            double avgMs = (sectionTotalNanos[i] / (double) frameCount) / 1_000_000.0;
            double minMs = sectionMinNanos[i] / 1_000_000.0;
            double maxMs = sectionMaxNanos[i] / 1_000_000.0;
            double pct = frameTotalNanos > 0 ? (sectionTotalNanos[i] * 100.0 / frameTotalNanos) : 0;

            sb.append(String.format("  %-20s avg=%.2fms  min=%.2fms  max=%.2fms  (%.1f%%)\n",
                sectionNames[i] + ":", avgMs, minMs, maxMs, pct));
        }

        if (counterCount > 0) {
            sb.append("  --- Counters (per frame) ---\n");
            for (int i = 0; i < counterCount; i++) {
                double avg = counterTotal[i] / (double) frameCount;
                sb.append(String.format("  %-20s avg=%.1f  min=%d  max=%d  total=%d\n",
                    counterNames[i] + ":", avg, counterMin[i], counterMax[i], counterTotal[i]));
            }
        }

        sb.append("=====================================");
        LOGGER.info(sb.toString());
    }

    private void reset() {
        frameCount = 0;
        frameTotalNanos = 0;
        frameMinNanos = Long.MAX_VALUE;
        frameMaxNanos = 0;

        for (int i = 0; i < sectionCount; i++) {
            sectionTotalNanos[i] = 0;
            sectionMinNanos[i] = Long.MAX_VALUE;
            sectionMaxNanos[i] = 0;
        }
        for (int i = 0; i < counterCount; i++) {
            counterTotal[i] = 0;
            counterMin[i] = Long.MAX_VALUE;
            counterMax[i] = 0;
        }
    }

    /** 基准测试时停用周期日志，改为累计数据。 */
    public void setBenchmarkMode(boolean benchmarkMode) {
        this.benchmarkMode = benchmarkMode;
        if (benchmarkMode) reset();
    }

    /** 返回最近一帧指定区间的耗时。 */
    public long getSectionTimeNanos(int sectionIdx) {
        return (sectionIdx >= 0 && sectionIdx < sectionCount) ? sectionLastNanos[sectionIdx] : 0;
    }

    /** 返回最近一帧指定计数器的值。 */
    public long getCounterValue(int counterIdx) {
        return (counterIdx >= 0 && counterIdx < counterCount) ? counterLastValue[counterIdx] : 0;
    }

    public int getSectionCount() { return sectionCount; }
    public String getSectionName(int idx) { return sectionNames[idx]; }
    public int getCounterCount() { return counterCount; }
    public String getCounterName(int idx) { return counterNames[idx]; }

    /** 供宿主接入 Tracy 等可选性能分析后端。 */
    public interface ProfileSink {
        boolean isEnabled();
        void plot(String name, double value);

        default ProfileScopeHandle begin(String name) {
            return NOOP_PROFILE_SCOPE;
        }
    }

    public interface ProfileScopeHandle extends AutoCloseable {
        default ProfileScopeHandle vertexCount(int value) {
            return this;
        }

        default ProfileScopeHandle surfaceCount(int value) {
            return this;
        }

        default ProfileScopeHandle bytes(long value) {
            return this;
        }

        @Override
        void close();
    }
}
