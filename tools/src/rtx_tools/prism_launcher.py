# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""使用拥有 Minecraft 的已登录 Microsoft 账号，通过 Prism 启动客户端。

已安装的启动器使用常规档案，便携版使用本次检出内的档案。
在专属实例中构建并安装模组，写入本次启动的 JVM 参数，启动 Prism 并跟踪游戏 JVM。
"""

from __future__ import annotations

import os
import subprocess
import sys
import time
from collections.abc import Callable
from pathlib import Path

from . import client, install, loader_registry, prism, runtime_compat, winproc
from . import config as tools_config
from .benchmark import runner, util
from .client import GameProcess, LaunchBlocked, LaunchRequest

INSTALL_URL = "https://prismlauncher.org"
# 首个在 --help 中列出 --world 的 Prism Launcher 版本，见 launcher/Application.cpp。--profile 更早可用。
MIN_PRISM_VERSION = "9.0"
# 首次启动时的最短等待时间。Prism 在启动 JVM 前还要下载约 1 GB 的 Minecraft、依赖库和资源。
# 启动停滞预算为零时，相应检测被关闭，
# 此时也由该值限制等待时间。
FIRST_LAUNCH_STARTUP_SECONDS = 600
STARTUP_POLL_SECONDS = 2.0
PRISM_EXIT_GRACE_SECONDS = 10
TOOL_OPTIONS_WARNING = (
    "JAVA_TOOL_OPTIONS does not reach a Prism-launched game; put JVM options in launch.jvmArgs in "
    "tools/config.local.json."
)
DETACHED_PROCESS = getattr(subprocess, "DETACHED_PROCESS", 0)
CREATE_NEW_PROCESS_GROUP = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)


def _mod_loader(config: dict) -> str:
    try:
        return tools_config.mod_loader(config)
    except RuntimeError as exc:
        raise LaunchBlocked(str(exc)) from exc


def _end(process: GameProcess) -> None:
    """若本启动器启动的 Prism 仍在运行，则结束该进程。"""
    if process.poll() is None:
        process.kill()
        try:
            process.wait(timeout=PRISM_EXIT_GRACE_SECONDS)
        except subprocess.TimeoutExpired:
            pass


def _normalized(text: str) -> str:
    return text.lower().replace("/", "\\")


def _game_needles(instance_dir: Path) -> set[str]:
    """确定如何在游戏 JVM 命令行中识别实例。

    命令行包含实例的原生库目录（MinecraftInstance::getNativePath）。Prism 通过标准输入把游戏目录交给 JVM，
    因此命令行中按实例目录和末尾路径分隔符匹配。对于系统代码页无法表示的路径，
    Prism 可能通过 FS::getPathNameInLocal8bit 提供 8.3 短路径，也要匹配该形式。
    """
    forms = [instance_dir, winproc.short_path(instance_dir)]
    return {_normalized(str(form)).rstrip("\\") + "\\" for form in forms if form is not None}


def _find_game(needles: set[str]) -> int | None:
    try:
        processes = runner.java_process_command_lines(required=True)
    except RuntimeError as exc:
        raise LaunchBlocked(
            "Cannot inspect running Java processes, so the tools cannot safely identify this instance's game. "
            "Check Windows Management Instrumentation and run the command again."
        ) from exc
    for pid, command_line in processes:
        if any(needle in _normalized(command_line) for needle in needles):
            return pid
    return None


def _preferred_account(config: dict) -> str | None:
    settings = config.get("prism")
    preferred = settings.get("account") if isinstance(settings, dict) else None
    return preferred.strip() if isinstance(preferred, str) and preferred.strip() else None


def _configured_jvm_args(config: dict) -> list[str]:
    launch = config.get("launch")
    if launch is None:
        return []
    if not isinstance(launch, dict):
        raise LaunchBlocked("launch in tools/config.local.json must be a JSON object.")
    args = launch.get("jvmArgs", [])
    if not isinstance(args, list) or not all(isinstance(arg, str) for arg in args):
        raise LaunchBlocked("launch.jvmArgs in tools/config.local.json must be a list of strings.")
    return args


def _window_size(config: dict) -> tuple[int, int] | None:
    render = config.get("render")
    if not isinstance(render, dict):
        return None
    width = render.get("overrideWidth")
    height = render.get("overrideHeight")
    if isinstance(width, int) and isinstance(height, int) and width > 0 and height > 0:
        return width, height
    return None


def _confirm_incompatible_runtime() -> bool:
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        return True
    try:
        answer = input("Continue launching without a working RTX Remix renderer? [y/N] ")
    except EOFError:
        return False
    return answer.strip().lower() in {"y", "yes"}


class PrismGame:
    """通过 Prism 启动的游戏。pid、poll 和 wait 跟踪游戏 JVM。

    Prism 通常会随游戏退出，但再次启动前必须确保它已结束。JVM 退出后，wait 最多留出
    PRISM_EXIT_GRACE_SECONDS 秒让 Prism 自行退出，随后结束该进程。terminate 和 kill 则先结束 JVM 再结束 Prism。
    """

    def __init__(self, game: GameProcess, prism_process: GameProcess) -> None:
        self.game = game
        self.prism = prism_process

    @property
    def pid(self) -> int:
        return self.game.pid

    def poll(self) -> int | None:
        return self.game.poll()

    def wait(self, timeout: float | None = None) -> int:
        code = self.game.wait(timeout)
        try:
            self.prism.wait(timeout=PRISM_EXIT_GRACE_SECONDS)
        except subprocess.TimeoutExpired:
            _end(self.prism)
        return code

    def terminate(self) -> None:
        try:
            self.game.terminate()
        finally:
            _end(self.prism)

    def kill(self) -> None:
        try:
            self.game.kill()
        finally:
            _end(self.prism)


class PrismLauncher:
    """使用与所选 Prism 可执行文件匹配的档案启动游戏。

    若未显式传入配置，每次使用时都会读取工具配置，使 tools/config.local.json 的修改在下次启动时生效。
    构造此对象时不会读取配置。
    """

    name = "prism"

    def __init__(
        self,
        config: dict | None = None,
        *,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
        confirm_incompatible_runtime: Callable[[], bool] = _confirm_incompatible_runtime,
    ) -> None:
        self._config = config
        self.data_dir = util.PRISM_DATA_DIR
        self.game_dir = util.RUN_DIR
        self.instance_id = prism.INSTANCE_ID
        self.instance_name = prism.INSTANCE_NAME
        self.sleep = sleep
        self.clock = clock
        self.confirm_incompatible_runtime = confirm_incompatible_runtime
        self._runtime_probe: runtime_compat.ProbeResult | None = None
        # 按路径及修改时间缓存 Prism 是否支持所需启动参数，避免反复调用较慢的 --help。
        self._launch_flags: dict[tuple[Path, int], bool] = {}

    @property
    def config(self) -> dict:
        return self._config if self._config is not None else tools_config.load_config()

    @config.setter
    def config(self, value: dict | None) -> None:
        self._config = value

    def describe(self) -> str:
        try:
            config = self.config
        except RuntimeError, OSError:
            return "Prism (cannot read the tools config)"
        try:
            exe = prism.find_executable(config)
        except LaunchBlocked:
            return "Prism (prism.executable not found)"
        if exe is None:
            return "Prism (not installed)"
        try:
            layout = self._layout(exe)
        except LaunchBlocked:
            return "Prism (cannot locate account profile)"
        try:
            supported = self._supports_launch_flags(exe)
        except LaunchBlocked:
            return "Prism (did not answer --help)"
        if not supported:
            return f"Prism (too old: needs {MIN_PRISM_VERSION} or newer)"
        try:
            accounts = prism.read_accounts(layout.data_dir)
        except LaunchBlocked:
            return "Prism (no Minecraft account signed in)"
        try:
            return f"Prism, signed in as {prism.select_account(accounts, _preferred_account(config)).name}"
        except prism.AccountBlocked as blocked:
            return f"Prism ({blocked.summary})"

    def check(self, *, interactive: bool = True) -> None:
        config = self.config
        exe = self._executable(config)
        layout = self._layout(exe)
        if not self._supports_launch_flags(exe):
            raise LaunchBlocked(
                f"{exe} is too old: the tools need Prism Launcher {MIN_PRISM_VERSION} or newer, whose --help lists "
                "--world and --profile. "
                f"Update it from {INSTALL_URL}, then run the command again."
            )
        self._refuse_a_running_prism(layout)
        self._refuse_a_running_game(_game_needles(self.game_dir.parent))
        # 打开登录流程会为 Prism 写入 Java 路径，所以先准备 JDK。
        self._java(runner.host_arch())
        try:
            self._account(config)
        except LaunchBlocked:
            if interactive:
                self.open_sign_in()
            raise

    def open_sign_in(self) -> None:
        """显示 Prism 窗口，供用户通过登录页或“账号”中的“管理账号”完成登录。"""
        exe = self._executable(self.config)
        layout = self._layout(exe)
        if not layout.uses_default_data_dir:
            prism.seed_launcher_config(layout.data_dir, self._java(runner.host_arch()))
        subprocess.Popen(
            prism.prism_command(layout),
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP,
        )

    def prepare(self, arch: str, *, build: bool) -> None:
        config = self.config
        layout = self._layout(self._executable(config))
        project = util.PROJECT_DIR
        mod_loader = _mod_loader(config)
        registry = loader_registry.load_registry()
        loader = registry.get(mod_loader)
        tasks = ["setupRuntime", *loader.prepare_tasks]
        if build:
            tasks.extend([loader.build_task, "-x", loader.test_task])
        util.run(
            [
                str(project / "gradlew.bat"),
                *tasks,
                *registry.gradle_arguments(loader.id),
                f"-Parch={arch}",
                "--console=plain",
                "--quiet",
            ],
            cwd=project,
            env=runner.gradle_env(),
        )
        mod_jar = install.development_mod_jar(project, mod_loader)
        if mod_jar is None:
            build_hint = "" if build else " Rerun without --no-build."
            raise LaunchBlocked(f"No {loader.display_name} mod JAR exists.{build_hint}")
        self._runtime_probe = runtime_compat.warn_if_incompatible(project, arch)
        if (
            self._runtime_probe is not None
            and self._runtime_probe.incompatible
            and not self.confirm_incompatible_runtime()
        ):
            raise LaunchBlocked("Launch cancelled: stage a Remix runtime compatible with this checkout and try again.")
        if (
            install.install_development_build(
                project,
                game_dir=self.game_dir,
                arch=arch,
                mod_loader=mod_loader,
                mod_jar=mod_jar,
            )
            != 0
        ):
            raise LaunchBlocked(f"Could not install the development build into {self.game_dir}; see the errors above.")
        prism.write_instance(
            layout.data_dir,
            instances_dir=layout.instances_dir,
            instance_id=layout.instance_id,
            instance_name=layout.instance_name,
            java=self._java(arch),
            jvm_args=[
                *prism.recommended_jvm_args(),
                *_configured_jvm_args(config),
            ],
            mod_loader=mod_loader,
            window_size=_window_size(config),
        )

    def prepare_packaged(self, arch: str) -> None:
        """安装打包完成的 JAR，无需提前暂存其中内嵌的运行时。"""
        config = self.config
        layout = self._layout(self._executable(config))
        project = util.PROJECT_DIR
        mod_loader = _mod_loader(config)
        registry = loader_registry.load_registry()
        loader = registry.get(mod_loader)
        if loader.prepare_tasks:
            util.run(
                [
                    str(project / "gradlew.bat"),
                    *loader.prepare_tasks,
                    *registry.gradle_arguments(loader.id),
                    f"-Parch={arch}",
                    "--console=plain",
                    "--quiet",
                ],
                cwd=project,
                env=runner.gradle_env(),
            )
        if install.packaged_mod_jar(project, mod_loader, arch) is None:
            raise LaunchBlocked(
                f"No packaged {loader.display_name} mod JAR compatible with {arch} exists. Rerun without --no-build."
            )
        self._runtime_probe = runtime_compat.warn_if_incompatible(
            project,
            arch,
            runtime_dir=project / "remix-runtime" / arch,
        )
        if (
            self._runtime_probe is not None
            and self._runtime_probe.incompatible
            and not self.confirm_incompatible_runtime()
        ):
            raise LaunchBlocked("Launch cancelled: stage a Remix runtime compatible with this checkout and try again.")
        if (
            install.install_packaged_build(
                project,
                game_dir=self.game_dir,
                arch=arch,
                mod_loader=mod_loader,
            )
            != 0
        ):
            raise LaunchBlocked(f"Could not install the packaged build into {self.game_dir}; see the errors above.")
        prism.write_instance(
            layout.data_dir,
            instances_dir=layout.instances_dir,
            instance_id=layout.instance_id,
            instance_name=layout.instance_name,
            java=self._java(arch),
            jvm_args=[
                *prism.recommended_jvm_args(),
                *_configured_jvm_args(config),
            ],
            mod_loader=mod_loader,
            window_size=_window_size(config),
        )

    def start(self, request: LaunchRequest) -> GameProcess:
        config = self.config
        exe = self._executable(config)
        layout = self._layout(exe)
        account = self._account(config)
        java = self._java(request.arch)
        configured_jvm_args = _configured_jvm_args(config)
        # 启动前再次检查。上一次 Prism 可能还在退出，或在准备期间已被重新打开。
        self._refuse_a_running_prism(layout)
        needles = _game_needles(self.game_dir.parent)
        self._refuse_a_running_game(needles)
        jvm_args = [
            *prism.recommended_jvm_args(),
            *configured_jvm_args,
            *client.preset_jvm_args(request.preset),
        ]
        if request.jfr_path is not None:
            depth = request.tracy_java_max_depth
            jvm_args += client.benchmark_jvm_args(
                request.jfr_path, runner.tracy_java_depth(config) if depth is None else depth
            )
        if "JAVA_TOOL_OPTIONS" in request.env:
            print(TOOL_OPTIONS_WARNING)
        # 先检查实例，确保在写入任何文件前就拒绝 JVM 无法接受的堆大小。
        prism.write_instance(
            layout.data_dir,
            instances_dir=layout.instances_dir,
            instance_id=layout.instance_id,
            instance_name=layout.instance_name,
            java=java,
            jvm_args=jvm_args,
            mod_loader=_mod_loader(config),
            window_size=_window_size(config),
        )
        if not layout.uses_default_data_dir:
            prism.seed_launcher_config(layout.data_dir, java)
        first_launch = self._first_launch()
        startup_seconds = (
            runner.benchmark_startup_stall_seconds(config)
            if request.startup_seconds is None
            else max(0, request.startup_seconds)
        )
        if first_launch or not startup_seconds:
            startup_seconds = max(FIRST_LAUNCH_STARTUP_SECONDS, startup_seconds)
        if not request.quiet:
            download = " (this first launch also downloads Minecraft)" if first_launch else ""
            print(f"Starting Minecraft through Prism as {account.name}{download}.")
        started_ns = time.time_ns()
        # Prism 控制台输出是调试日志，数据目录下的 logs 中也会保留一份。
        # 测试工具传入输出流以纳入运行日志。
        # 交互启动时不传流，丢弃这部分输出以免刷屏。
        launch_env = dict(request.env)
        if layout.uses_default_data_dir and (configured_data_dir := os.environ.get(prism.DATA_DIR_ENV)):
            launch_env[prism.DATA_DIR_ENV] = configured_data_dir
        process = subprocess.Popen(
            prism.launch_command(layout, profile=account.name, world=request.quick_play_world),
            env=launch_env,
            stdout=subprocess.DEVNULL if request.stdout is None else request.stdout,
            stderr=subprocess.DEVNULL if request.stderr is None else request.stderr,
        )
        try:
            pid = self._wait_for_game(process, needles, started_ns, startup_seconds)
        except BaseException:
            # Prism 可能在上次轮询后启动了 JVM，结束 Prism 并不会结束游戏。
            # 先结束 Prism，再执行下方检查，避免检查后又启动游戏。
            try:
                _end(process)
            finally:
                if (late := _find_game(needles)) is not None:
                    winproc.PidProcess(late).terminate()
            raise
        return PrismGame(winproc.PidProcess(pid), process)

    def log_files(self, since_ns: int) -> list[Path]:
        """收集游戏自 since_ns 以来写入的日志。

        依次列出游戏日志、Remix 运行时日志、Minecraft 客户端崩溃报告及 JVM 崩溃日志，使崩溃信息出现在运行日志末尾。
        Prism 保留游戏的控制台输出，不对外转发，因此这些文件是查询游戏输出的唯一记录。
        早期日志原地保留。Minecraft 启动时会自行归档 latest.log，旧崩溃日志也有诊断价值，但两者都不属于本次启动。
        """
        candidates = [
            self.game_dir / "logs" / "latest.log",
            self.game_dir / "rtx-remix" / "logs" / "remix-dxvk.log",
            *sorted(self.game_dir.glob("crash-reports/crash-*-client.txt")),
            *sorted(self.game_dir.glob("hs_err_pid*.log")),
        ]
        files = []
        for path in candidates:
            try:
                if path.stat().st_mtime_ns > since_ns:
                    files.append(path)
            except OSError:
                continue
        return files

    def _executable(self, config: dict) -> Path:
        exe = prism.find_executable(config)
        if exe is None:
            raise LaunchBlocked(
                f"Prism Launcher is not installed. Install it from {INSTALL_URL}, or set prism.executable in "
                "tools/config.local.json to its prismlauncher.exe, then run the command again."
            )
        return exe

    def refresh_layout(self) -> None:
        """在命令使用当前启动器之前确定游戏目录。"""
        exe = prism.find_executable(self.config)
        if exe is None:
            self.data_dir = util.PRISM_DATA_DIR
            self.game_dir = util.PRISM_DATA_DIR / "instances" / prism.INSTANCE_ID / ".minecraft"
            self.instance_id = prism.INSTANCE_ID
            self.instance_name = prism.INSTANCE_NAME
            return
        self._layout(exe)

    def _layout(self, exe: Path) -> prism.PrismLayout:
        layout = prism.launcher_layout(exe, util.PRISM_DATA_DIR, util.PROJECT_DIR)
        self.data_dir = layout.data_dir
        self.game_dir = layout.game_dir
        self.instance_id = layout.instance_id
        self.instance_name = layout.instance_name
        return layout

    def _supports_launch_flags(self, exe: Path) -> bool:
        try:
            key = (exe, exe.stat().st_mtime_ns)
        except OSError:
            return prism.supports_launch_flags(exe)
        if key not in self._launch_flags:
            self._launch_flags[key] = prism.supports_launch_flags(exe)
        return self._launch_flags[key]

    def _refuse_a_running_prism(self, layout: prism.PrismLayout) -> None:
        """同一数据目录下若 Prism 已在运行，启动请求会转交已有进程，而该进程并不了解当前命令的配置。"""
        try:
            running = prism.running_prism_pids(
                layout.data_dir,
                executable=layout.executable,
                uses_default_data_dir=layout.uses_default_data_dir,
                required=True,
            )
        except RuntimeError as exc:
            raise LaunchBlocked(
                "Cannot inspect running Prism processes, so the tools cannot safely determine whether this checkout's "
                "launcher is already open. Check Windows Management Instrumentation and run the command again."
            ) from exc
        if running:
            pids = ", ".join(str(pid) for pid in running)
            raise LaunchBlocked(
                f"Prism is already running on this checkout's data folder {self.data_dir} (process {pids}). A launch "
                f"would go to it and lose this command's settings; close the {self.instance_name} Prism window for "
                "this checkout and run the command again."
            )

    def _refuse_a_running_game(self, needles: set[str]) -> None:
        """避免把 Prism 退出后仍在运行的旧游戏误认为本次启动的游戏。"""
        if (pid := _find_game(needles)) is not None:
            raise LaunchBlocked(
                f"Minecraft is already running from this checkout's {self.instance_name} instance (process {pid}). "
                "Close it and run the command again."
            )

    def _account(self, config: dict) -> prism.PrismAccount:
        return prism.select_account(prism.read_accounts(self.data_dir), _preferred_account(config))

    def _java(self, arch: str) -> Path:
        """按清单选择与游戏和原生库架构匹配的 javaw.exe。"""
        detected = runner.detect_java_home()
        home = prism.find_game_jdk(arch, detected)
        if home is None:
            registry = loader_registry.load_registry()
            raise LaunchBlocked(
                f"Minecraft {registry.minecraft_version} in Prism needs a 64-bit JDK "
                f"{registry.java_runtime} for {arch}. The detected JDK ({detected or 'none'}) is not one, and none is "
                "in %LOCALAPPDATA%\\RtxRemixMinecraft, Gradle toolchains or Program Files. "
                f"Install a JDK {registry.java_runtime} for {arch}, set JAVA_HOME to it, and run the command again."
            )
        return home / "bin" / "javaw.exe"

    def _first_launch(self) -> bool:
        """判断 Prism 是否还可能需要下载 Minecraft。

        实例尚未成功运行过游戏，或 Prism 尚无固定版本的客户端 JAR 时，启动前仍可能下载客户端、依赖库和资源。
        JAR 位于 libraries/<group path>/<artifact>/<version>/，参见 launcher/minecraft/GradleSpecifier.h 的
        GradleSpecifier::toPath。
        """
        version = loader_registry.load_registry().minecraft_version
        jar = self.data_dir / "libraries" / "com" / "mojang" / "minecraft" / version / f"minecraft-{version}-client.jar"
        return not (jar.is_file() and (self.game_dir / "logs" / "latest.log").is_file())

    def _wait_for_game(self, process: GameProcess, needles: set[str], started_ns: int, seconds: int) -> int:
        """在 Prism 启动游戏后取得游戏 JVM 的 PID。

        若 Prism 先退出、自 started_ns 以来已有游戏日志却无可跟踪的 JVM，或已等满 seconds 秒，则均视为启动失败。
        """
        deadline = self.clock() + seconds
        while True:
            # 在扫描之前读取，确保写入这些记录且仍在运行的 JVM 会出现在扫描结果中。
            left_behind = self.log_files(started_ns)
            if (pid := _find_game(needles)) is not None:
                return pid
            if left_behind:
                logs = ", ".join(str(path) for path in left_behind)
                raise client.GameExitedEarly(f"The game exited as it started; see {logs}", logs=tuple(left_behind))
            if process.poll() is not None or self.clock() >= deadline:
                raise LaunchBlocked(
                    f"Prism did not start the game; check launch.jvmArgs and see {self.data_dir / 'logs'}"
                )
            self.sleep(STARTUP_POLL_SECONDS)
