# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""开发工具通过此处的客户端启动器运行 Minecraft，并使用它管理的游戏目录。"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import IO, Protocol

from .benchmark import util


class LaunchBlocked(RuntimeError):
    """客户端无法启动。消息会原样显示给用户，需说明解决办法。"""


class GameExitedEarly(LaunchBlocked):
    """游戏在启动器开始跟踪前已经启动并退出。

    logs 保存游戏为本次启动写下的日志，可据此定位原因。测试工具应将其视为一次失败的运行。
    """

    def __init__(self, message: str, *, logs: tuple[Path, ...]) -> None:
        super().__init__(message)
        self.logs = logs


class GameProcess(Protocol):
    """工具跟踪和停止客户端时使用的 subprocess.Popen 接口子集。"""

    @property
    def pid(self) -> int: ...

    def poll(self) -> int | None: ...

    def wait(self, timeout: float | None = None) -> int: ...

    def terminate(self) -> None: ...

    def kill(self) -> None: ...


@dataclass(frozen=True)
class LaunchRequest:
    arch: str
    env: Mapping[str, str]
    stdout: IO[str] | None = None
    stderr: IO[str] | None = None
    quick_play_world: str | None = None
    # None 表示 Custom，启动时不传递预设。
    preset: str | None = None
    jfr_path: Path | None = None
    tracy_java_max_depth: int | None = None
    quiet: bool = False
    # 测试工具确定的游戏启动等待时长，已考虑环境变量覆盖。
    # 传入 None 时由启动器自行读取工具配置。
    startup_seconds: int | None = None


class ClientLauncher(Protocol):
    name: str
    game_dir: Path

    def describe(self) -> str:
        """为控制面板提供一行描述，注明使用的启动器和游戏账号。"""
        ...

    def check(self, *, interactive: bool = True) -> None:
        """无法启动客户端时抛出 LaunchBlocked。interactive=False 时不得打开任何窗口。"""
        ...

    def prepare(self, arch: str, *, build: bool) -> None: ...

    def prepare_packaged(self, arch: str) -> None: ...

    def start(self, request: LaunchRequest) -> GameProcess: ...

    def log_files(self, since_ns: int) -> list[Path]:
        """获取启动器自 since_ns 起修改的日志，用于诊断启动失败。"""
        ...


_active: ClientLauncher | None = None


def active() -> ClientLauncher:
    global _active
    if _active is None:
        # 启动器模块也会导入本模块，因此将导入放在此处。
        from .prism_launcher import PrismLauncher

        _active = PrismLauncher()
    refresh_layout = getattr(_active, "refresh_layout", None)
    if refresh_layout is not None:
        refresh_layout()
        util.RUN_DIR = _active.game_dir
    return _active


def use(launcher: ClientLauncher) -> None:
    """切换到指定启动器，并将运行目录指向该启动器的游戏目录。"""
    global _active
    _active = launcher
    util.RUN_DIR = launcher.game_dir


def benchmark_jvm_args(jfr_path: Path, tracy_java_max_depth: int) -> list[str]:
    """返回基准测试录制时 build.gradle 传给 runClient 的 JFR 与 Tracy Java 阶段参数。"""
    jfr = str(jfr_path).replace("\\", "/")
    return [
        f"-Drtxremix.benchmark.jfrPath={jfr}",
        "-Drtxremix.profile.javaPhases=true",
        f"-Drtxremix.profile.tracyJavaMaxDepth={tracy_java_max_depth}",
        "-XX:FlightRecorderOptions=stackdepth=256",
        # maxsize=0 取消 JDK 21 默认的 250 MB 磁盘上限，长时间录制也能保留最早的帧。
        "-XX:StartFlightRecording=name=rtx-benchmark,settings=profile,disk=true,dumponexit=false,maxsize=0",
    ]


def preset_jvm_args(preset: str | None) -> list[str]:
    """为单次启动选择 Remix 画质预设的参数。None 表示 Custom，不传任何预设。"""
    return [] if preset is None else [f"-Drtxremix.preset={preset}"]
