# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""查找 Prism Launcher、选择账号并确定本次检出所用的启动器数据目录。

此处只提供基础操作，不启动游戏。对 accounts.json 只读取账号类型、档案名、游戏所有权和活动标志，
同文件中的令牌始终留在原处。
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import struct
from dataclasses import dataclass
from pathlib import Path

from . import loader_registry
from .benchmark import util
from .client import LaunchBlocked

INSTANCE_ID = "rtx-remix-dev"
INSTANCE_NAME = "RTX Remix Dev"
# packaging/installer.ps1 安装其管理的便携版 Prism 的位置。
MANAGED_PORTABLE_DIR = Path(os.environ.get("LOCALAPPDATA", "")) / "RtxRemixMinecraft" / "PrismLauncher"
DATA_DIR_ENV = "PRISMLAUNCHER_DATA_DIR"
ACCOUNTS_FORMAT_VERSION = 3
# JVM 堆大小上下限各自支持的两种写法及可接受的容量格式。
MAX_HEAP_OPTIONS = ("-Xmx", "-XX:MaxHeapSize=")
MIN_HEAP_OPTIONS = ("-Xms", "-XX:InitialHeapSize=")
# Prism 启动前会检查 JvmArgs。若其中有被禁止的参数，就弹出模态警告并取消启动。
# 对应 launcher/LaunchController.cpp 的 LaunchController::executeTask 调用的
# launcher/JavaCommon.cpp 中的 JavaCommon::checkJVMArgs。参数 -XX-MaxHeapSize 沿用 Prism 自身的拼写。
PRISM_REFUSED_JVM_ARG = re.compile(r"-XX:PermSize=|-Xm[sx]|-XX-MaxHeapSize|-XX:InitialHeapSize|-version:")
HEAP_SIZE = re.compile(r"(\d+)([kKmMgGtT]?)")
HEAP_UNIT_BYTES = {"": 1, "k": 1 << 10, "m": 1 << 20, "g": 1 << 30, "t": 1 << 40}
# Prism 默认的 MinMemAlloc，见 launcher/Application.cpp 的 Application::Application。
PRISM_MIN_HEAP_MIB = 512
# 除非设置 IgnoreJavaCompatibility，否则 Prism 会拒绝不在 Minecraft 的 compatibleJavaMajors 中的主版本，
# 详见 VerifyJavaInstall::executeTask。project-state.json 已指定所需版本。
PE_MACHINE_ARCH = {0x8664: "win64", 0xAA64: "arm64"}
JAVA_VERSION_LINE = re.compile(r'^JAVA_VERSION="(\d+(?:\.\d+)*)', re.MULTILINE)

# 若尚无账号登录，Prism 会打开设置向导的登录页，见 launcher/Application.cpp 的 Application::createSetupWizard。
# 登录后则打开主窗口，可依次进入“账号”“管理账号”“添加 Microsoft 账号”。
SIGN_IN_STEPS = (
    "Run tools\\rtx.bat prism signin, sign in on the page Prism shows (or Accounts > "
    "Manage Accounts > Add Microsoft) with the Microsoft account that owns Minecraft: Java Edition, close Prism, then "
    "run the command again."
)
# 供 prism signin 使用。该命令已打开 Prism，后续步骤从应用内开始。
SIGN_IN_OPENED_STEPS = (
    "In Prism, sign in on the page Prism shows (or Accounts > Manage Accounts > Add Microsoft) with "
    "the Microsoft account that owns Minecraft: Java Edition, close Prism, then run your launch command again."
)


@dataclass(frozen=True)
class PrismAccount:
    kind: str
    name: str
    owns_minecraft: bool
    active: bool


@dataclass(frozen=True)
class PrismLayout:
    """获取可执行文件必须使用的数据根目录和实例。

    已安装的 Prism 继续使用自身的常规账号存储。便携版则可将整个启动器档案保留在当前检出目录内。
    """

    executable: Path
    data_dir: Path
    instances_dir: Path
    instance_id: str
    instance_name: str
    uses_default_data_dir: bool

    @property
    def game_dir(self) -> Path:
        return self.instances_dir / self.instance_id / ".minecraft"


def _instances_dir(data_dir: Path) -> Path:
    """读取 Prism 档案配置选定的实例根目录，未设置时采用默认值。"""
    try:
        text = (data_dir / "prismlauncher.cfg").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return data_dir / "instances"
    match = re.search(r"^InstanceDir=(.*)$", text, re.MULTILINE)
    if match is None or not (value := match.group(1).strip().strip('"')):
        return data_dir / "instances"
    path = Path(value)
    return path if path.is_absolute() else data_dir / path


def launcher_layout(executable: Path, checkout_data_dir: Path, project_dir: Path) -> PrismLayout:
    """为指定 Prism 程序选择档案和不会与现有实例冲突的实例。"""
    if (executable.parent / "portable.txt").is_file():
        return PrismLayout(
            executable,
            checkout_data_dir,
            _instances_dir(checkout_data_dir),
            INSTANCE_ID,
            INSTANCE_NAME,
            False,
        )
    configured_data_dir = os.environ.get(DATA_DIR_ENV)
    app_data = os.environ.get("APPDATA")
    if not configured_data_dir and not app_data:
        raise LaunchBlocked(
            f"Neither {DATA_DIR_ENV} nor APPDATA is set, so the tools cannot locate installed Prism Launcher's "
            "account store. Use an official portable Prism build or restore APPDATA, then run the command again."
        )
    identity = os.path.normcase(str(project_dir.resolve()))
    suffix = hashlib.sha256(identity.encode("utf-8")).hexdigest()[:10]
    label = re.sub(r"[^a-z0-9]+", "-", project_dir.name.lower()).strip("-") or "checkout"
    instance_id = f"{INSTANCE_ID}-{label[:32]}-{suffix}"
    data_dir = Path(configured_data_dir) if configured_data_dir else Path(app_data or "") / "PrismLauncher"
    return PrismLayout(
        executable,
        data_dir,
        _instances_dir(data_dir),
        instance_id,
        f"{INSTANCE_NAME} ({project_dir.name}, {suffix})",
        True,
    )


def find_executable(config: dict) -> Path | None:
    """查找要使用的 Prism 程序。

    若配置了路径，该程序必须存在。若未配置，则依次查找安装器管理的便携版、PATH 中的程序和按用户安装的版本。
    不能在配置路径无效时自动改用其他 Prism，因为不同版本可能会读写同一份数据。
    """
    prism_config = config.get("prism")
    configured = prism_config.get("executable") if isinstance(prism_config, dict) else None
    if isinstance(configured, str) and configured.strip():
        path = Path(configured)
        if path.is_file():
            return path
        raise LaunchBlocked(
            f"prism.executable is {path}, which is not a file. Point it at prismlauncher.exe, or remove it from "
            "tools/config.local.json to let the tools find Prism."
        )
    candidates = [MANAGED_PORTABLE_DIR / "prismlauncher.exe"]
    on_path = shutil.which("prismlauncher")
    if on_path:
        candidates.append(Path(on_path))
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        candidates.append(Path(local_app_data) / "Programs" / "PrismLauncher" / "prismlauncher.exe")
    return next((path for path in candidates if path.is_file()), None)


def _unreadable_accounts(path: Path) -> LaunchBlocked:
    return LaunchBlocked(f"Prism's account list {path} is unreadable or in an unknown format. {SIGN_IN_STEPS}")


def _section(entry: dict, key: str) -> dict:
    value = entry.get(key)
    return value if isinstance(value, dict) else {}


def read_accounts(data_dir: Path) -> list[PrismAccount]:
    """获取已登录 data_dir 的账号。

    若文件缺失，视为没有登录账号。若无法读取，则阻止启动并提示登录步骤。错误消息不得引用包含令牌的文件内容。
    """
    path = data_dir / "accounts.json"
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return []
    except OSError, ValueError:
        # 不保留异常链。JSONDecodeError 包含整份文档，其中可能有令牌。
        raise _unreadable_accounts(path) from None
    if not isinstance(data, dict) or data.get("formatVersion") != ACCOUNTS_FORMAT_VERSION:
        raise _unreadable_accounts(path)
    entries = data.get("accounts")
    if not isinstance(entries, list):
        raise _unreadable_accounts(path)
    accounts = []
    for entry in entries:
        if not isinstance(entry, dict):
            continue
        kind = entry.get("type")
        name = _section(entry, "profile").get("name")
        accounts.append(
            PrismAccount(
                kind=kind if isinstance(kind, str) else "",
                name=name if isinstance(name, str) else "",
                owns_minecraft=_section(entry, "entitlement").get("ownsMinecraft") is True,
                active=entry.get("active") is True,
            )
        )
    return accounts


class AccountBlocked(LaunchBlocked):
    """没有可用于启动游戏的已登录账号。summary 是控制面板启动器行显示的简短说明。"""

    def __init__(self, message: str, summary: str) -> None:
        super().__init__(message)
        self.summary = summary


def _owns_minecraft(account: PrismAccount) -> bool:
    return account.kind == "MSA" and account.owns_minecraft


def select_account(accounts: list[PrismAccount], preferred: str | None) -> PrismAccount:
    """选择用于游戏的账号。

    若指定首选档案名则必须使用它，否则优先选择当前活动账号，最后尝试唯一拥有游戏的 Microsoft 账号。
    首选账号未登录时应阻止启动，避免切换到其他身份。所选账号也必须是拥有 Minecraft 的 Microsoft 账号。
    启动时按档案名指定账号，而 Prism 始终使用列表中第一个同名账号，不考虑其类型。
    详见 launcher/minecraft/auth/AccountList.cpp 的 AccountList::getAccountByProfileName。
    若有其他同名账号排在前面，也必须阻止启动，避免离线账号取代已登录的账号。
    """
    owning = [a for a in accounts if _owns_minecraft(a)]
    if preferred:
        chosen = next((a for a in accounts if a.name == preferred), None)
        if chosen is None:
            signed_in = ", ".join(repr(a.name) for a in accounts if a.name) or "none"
            raise AccountBlocked(
                f"prism.account is {preferred!r}, but no account in Prism's selected profile has that profile "
                f"name (signed in: {signed_in}). {SIGN_IN_STEPS}",
                f"prism.account {preferred} not signed in",
            )
    else:
        chosen = next((a for a in accounts if a.active), None) or (owning[0] if len(owning) == 1 else None)
    if chosen is None and len(owning) > 1:
        raise AccountBlocked(
            "Several Microsoft accounts in Prism's selected profile own Minecraft. Set prism.account in "
            f"tools/config.local.json to the profile name to use. {SIGN_IN_STEPS}",
            "several Microsoft accounts; set prism.account",
        )
    if chosen is None:
        raise AccountBlocked(
            f"No Microsoft account is signed in to Prism's selected profile. {SIGN_IN_STEPS}",
            "no Minecraft account signed in",
        )
    namesakes = [a for a in accounts if a.name == chosen.name]
    if namesakes[0] is not chosen or (not _owns_minecraft(chosen) and any(map(_owns_minecraft, namesakes))):
        raise AccountBlocked(
            f"{len(namesakes)} accounts in Prism's selected profile are named {chosen.name!r}, and Prism plays as the "
            "first of them in its account list, whatever its type. In Prism's Accounts page, remove each "
            f"{chosen.name!r} account other than the Microsoft account that owns Minecraft, close Prism, then run the "
            "command again.",
            f"several accounts named {chosen.name}",
        )
    if not _owns_minecraft(chosen):
        if preferred:
            summary = f"prism.account {chosen.name} does not own Minecraft"
        elif len(owning) > 1:
            summary = "several Microsoft accounts; set prism.account"
        elif owning:
            # Prism 会优先使用当前活动账号，而它恰好不是唯一拥有游戏的那个账号。
            summary = f"active account{f' {chosen.name}' if chosen.name else ''} does not own Minecraft"
        else:
            summary = "no Minecraft account signed in"
        raise AccountBlocked(
            f"Prism account {chosen.name!r} is not a Microsoft account that owns Minecraft. {SIGN_IN_STEPS}", summary
        )
    return chosen


def java_version(home: Path) -> tuple[int, ...] | None:
    """读取 Java 安装目录 release 文件中的版本号，去掉 Java 8 的前导 1。未列出版本时返回 None。"""
    try:
        text = (home / "release").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None
    match = JAVA_VERSION_LINE.search(text)
    if match is None:
        return None
    version = tuple(int(part) for part in match.group(1).split("."))
    return version[1:] if version[0] == 1 and len(version) > 1 else version


def executable_arch(exe: Path) -> str | None:
    """从 Windows 可执行文件的 PE 头读取目标架构，返回 win64、arm64 或 None。"""
    try:
        with exe.open("rb") as handle:
            if handle.read(2) != b"MZ":
                return None
            handle.seek(0x3C)
            (offset,) = struct.unpack("<I", handle.read(4))
            handle.seek(offset)
            header = handle.read(6)
    except OSError, struct.error:
        return None
    if len(header) != 6 or header[:4] != b"PE\0\0":
        return None
    return PE_MACHINE_ARCH.get(struct.unpack("<H", header[4:])[0])


def _is_game_jdk(home: Path, arch: str, major: int) -> bool:
    version = java_version(home)
    return version is not None and version[0] == major and executable_arch(home / "bin" / "javaw.exe") == arch


def _installed_jdk_folders(major: int) -> list[list[Path]]:
    """优先检查用户明确指定的运行时和安装向导的目录，再寻找 Gradle 和常用厂商的 JDK。"""
    folders: list[list[Path]] = []
    if configured := os.environ.get(f"JAVA{major}_HOME"):
        folders.append([Path(configured)])
    if local := os.environ.get("LOCALAPPDATA"):
        folders.append([Path(local) / "RtxRemixMinecraft" / f"jdk-{major}"])
    gradle_home = os.environ.get("GRADLE_USER_HOME")
    gradle_jdks = (Path(gradle_home) if gradle_home else Path.home() / ".gradle") / "jdks"
    folders.append([*gradle_jdks.glob("*"), *gradle_jdks.glob("*/*")])
    if program_files := os.environ.get("ProgramFiles"):
        folders += [
            sorted((Path(program_files) / vendor).glob(f"jdk-{major}*"))
            for vendor in ("Eclipse Adoptium", "Microsoft", "Java", "Java/latest")
        ]
    return folders


def find_game_jdk(arch: str, java_home: Path | None) -> Path | None:
    """游戏运行时和 Gradle 的编译工具链可以使用不同版本。"""
    major = loader_registry.load_registry().java_runtime
    if java_home is not None and _is_game_jdk(java_home, arch, major):
        return java_home
    for candidates in _installed_jdk_folders(major):
        found = [home for home in candidates if _is_game_jdk(home, arch, major)]
        if found:
            return max(found, key=lambda home: (java_version(home) or (), home.name))
    return None


def recommended_jvm_args() -> list[str]:
    """由安装器维护、开发启动流程共用的推荐 JVM 参数。"""
    path = util.PROJECT_DIR / "packaging" / "installer.ps1"
    pattern = r"^[ \t]*\$script:RECOMMENDED_JVM_ARGS[ \t]*=[ \t]*'((?:[^']|'')*)'"
    match = re.search(pattern, path.read_text(encoding="utf-8"), re.MULTILINE)
    if match is None:
        raise RuntimeError(f"{path} has no $script:RECOMMENDED_JVM_ARGS string assignment")
    return match.group(1).replace("''", "'").split()


def _ini_value(value: str) -> str:
    """为未包含 ConfigVersion 的 Prism 配置文件转义字段值，本模块正是按这种格式写入。

    解析规则见 develop 分支 launcher/settings/INIFile.cpp 的 parseOldFileFormat。反斜杠用于转义，# 表示注释开始。
    若值两端有引号，且包含分号、等号或逗号，解析器会移除最外层的一对引号。
    """
    value = value.replace("\\", "\\\\").replace("#", "\\#")
    if len(value) >= 2 and value[0] == value[-1] == '"' and any(char in value for char in ";=,"):
        value = f'"{value}"'
    return value


def _write_ini(path: Path, entries: list[tuple[str, str]], *, header: str | None = None) -> None:
    lines = [] if header is None else [header]
    lines.extend(f"{key}={_ini_value(value)}" for key, value in entries)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\r\n")


def seed_launcher_config(data_dir: Path, java: Path) -> None:
    """为全新数据目录写入 prismlauncher.cfg，跳过初次启动向导中的语言、Java 和主题页以及更新检查。

    已有文件归用户所有，保持原样。
    """
    path = data_dir / "prismlauncher.cfg"
    if path.exists():
        return
    _write_ini(
        path,
        [
            ("Language", "en_US"),
            ("JavaPath", java.as_posix()),
            ("IgnoreJavaWizard", "true"),
            ("UserAskedAboutAutomaticJavaDownload", "true"),
            # 主题和图标 ID 均已注册才跳过主题页。dark 即 DarkTheme::id()，见 launcher/ui/themes/DarkTheme.cpp:42。
            # pe_colored 位于 ThemeManager::s_builtinIcons 首项，见 launcher/ui/themes/ThemeManager.h:94。
            # Application::createSetupWizard 默认回退到该图标主题，见 launcher/Application.cpp:1281。
            # system 并非固定值，它采用宿主报告的 Qt 样式名。
            ("ApplicationTheme", "dark"),
            ("IconTheme", "pe_colored"),
            # packaging/installer.ps1 中 Disable-PrismUpdateCheck 写入的配置键。
            ("AutoCheckUpdates", "false"),
            ("AutoUpdate", "false"),
        ],
        header="[General]",
    )


def join_jvm_args(args: list[str]) -> str:
    """生成可由 Prism 还原为原始参数列表的单个 JvmArgs 值。

    解析规则见 launcher/Commandline.cpp 的 Commandline::splitArgs。Prism 按引号外的空格拆分参数，
    引号外的反斜杠保留字面含义。引号内，9.4 允许反斜杠转义任意字符，develop 分支只允许转义引号和反斜杠。
    含空白或引号的参数统一用双引号包围，并转义其中的反斜杠和双引号，以兼容两种规则。
    只有反斜杠的参数即使不加引号也能正确解析，这里仍按相同方式加引号。
    """
    return " ".join(
        '"' + arg.replace("\\", "\\\\").replace('"', '\\"') + '"'
        if any(char.isspace() or char in "\\\"'" for char in arg)
        else arg
        for arg in args
    )


def _heap_mib(jvm_args: list[str], options: tuple[str, ...]) -> int | None:
    """获取 jvm_args 中最后一个匹配 options 的选项设置的堆容量，以 MiB 为单位向上取整。

    没有相关设置时返回 None。若指定 JVM 不接受的容量，则阻止启动。
    """
    for arg in reversed(jvm_args):
        option = next((option for option in options if arg.startswith(option)), None)
        if option is None:
            continue
        match = HEAP_SIZE.fullmatch(arg.removeprefix(option))
        if match is None:
            raise LaunchBlocked(
                f"{arg} is not a heap size the JVM accepts: give a whole number with an optional k, m, g, or t. "
                "Correct it in launch.jvmArgs in tools/config.local.json and run the command again."
            )
        size = int(match.group(1)) * HEAP_UNIT_BYTES[match.group(2).lower()]
        return -(-size // HEAP_UNIT_BYTES["m"])
    return None


def _memory_settings(jvm_args: list[str]) -> list[tuple[str, str]]:
    """将 jvm_args 要求的堆容量转换成 Prism 实例内存设置。

    Prism 会拒绝 JvmArgs 中的堆大小选项，具体见 PRISM_REFUSED_JVM_ARG，因此只能通过实例设置指定。
    Prism 会在 JvmArgs 后追加 -Xms<MinMemAlloc>m -Xmx<MaxMemAlloc>m。若不配置，内存至少为 6 GiB 的设备
    默认最大堆为 4096 MiB。详见 launcher/minecraft/MinecraftInstance.cpp 的 MinecraftInstance::javaArguments
    以及 launcher/SysInfo.cpp 的 SysInfo::defaultMaxJvmMem。
    这些设置仅在启用 OverrideMemory 后生效（MinecraftInstance::loadSpecificSettings），且会同时设置两项容量。
    因此若只指定了初始堆而未指定最大堆，必须阻止启动。初始堆不能超过最大堆，否则 Prism 会交换两者。
    在同一开关控制下，若可用内存低于 MaxMemAlloc 的 70%，Prism 会弹出模态确认框，阻塞无窗口启动。
    因此需关闭 LowMemWarning，详见 launcher/minecraft/launch/EnsureAvailableMemory.cpp 中的
    EnsureAvailableMemory::executeTask。
    """
    maximum = _heap_mib(jvm_args, MAX_HEAP_OPTIONS)
    minimum = _heap_mib(jvm_args, MIN_HEAP_OPTIONS)
    if maximum is None:
        if minimum is not None:
            initial = next(arg for arg in reversed(jvm_args) if arg.startswith(MIN_HEAP_OPTIONS))
            raise LaunchBlocked(
                f"{initial} sets an initial heap without a maximum, and Prism sets the two together. Add an -Xmx to "
                "launch.jvmArgs in tools/config.local.json, or remove the initial heap, and run the command again."
            )
        return []
    return [
        ("OverrideMemory", "true"),
        ("MinMemAlloc", str(min(PRISM_MIN_HEAP_MIB if minimum is None else minimum, maximum))),
        ("MaxMemAlloc", str(maximum)),
        ("LowMemWarning", "false"),
    ]


def instance_jvm_args(jvm_args: list[str]) -> list[str]:
    """将 jvm_args 转为实例的 JvmArgs，剔除由 _memory_settings 转交给 Prism 内存设置的堆容量参数。

    若仍存在 Prism 不接受的其他参数，则阻止启动。
    """
    for arg in jvm_args:
        if any(ord(char) < 32 for char in arg):
            raise LaunchBlocked(
                f"{arg!r} contains a control character that cannot be written safely to Prism's instance.cfg. "
                "Remove it from launch.jvmArgs in tools/config.local.json and run the command again."
            )
    kept = [arg for arg in jvm_args if not arg.startswith(MAX_HEAP_OPTIONS + MIN_HEAP_OPTIONS)]
    for arg in kept:
        if PRISM_REFUSED_JVM_ARG.search(arg):
            raise LaunchBlocked(
                f"Prism refuses to launch with {arg} in the game's JVM arguments. Remove it from launch.jvmArgs in "
                "tools/config.local.json and run the command again."
            )
    return kept


def write_instance(
    data_dir: Path,
    *,
    instances_dir: Path | None = None,
    instance_id: str = INSTANCE_ID,
    instance_name: str = INSTANCE_NAME,
    java: Path,
    jvm_args: list[str],
    mod_loader: str | None = None,
    window_size: tuple[int, int] | None = None,
) -> Path:
    """按清单固定的 Minecraft 和加载器版本写入实例，并返回游戏目录。"""
    registry = loader_registry.load_registry()
    loader = registry.get(mod_loader or registry.default_id)
    loader_component = {
        "cachedName": loader.prism.name,
        "uid": loader.prism.uid,
        "version": loader.prism.version,
    }
    memory = _memory_settings(jvm_args)
    instance_args = instance_jvm_args(jvm_args)
    instance_dir = (data_dir / "instances" if instances_dir is None else instances_dir) / instance_id
    game_dir = instance_dir / ".minecraft"
    game_dir.mkdir(parents=True, exist_ok=True)
    _write_ini(
        instance_dir / "instance.cfg",
        [
            ("InstanceType", "OneSix"),
            ("name", instance_name),
            ("OverrideJavaLocation", "true"),
            ("AutomaticJava", "false"),
            ("JavaVersion", str(registry.java_runtime)),
            # 已按清单核实运行时版本和架构。旧版游戏在 Prism 中默认只接受随附的 Java 主版本。
            ("IgnoreJavaCompatibility", str(registry.java_runtime != registry.java_target).lower()),
            ("JavaPath", java.as_posix()),
            ("OverrideJavaArgs", "true"),
            ("JvmArgs", join_jvm_args(instance_args)),
            *(
                [
                    ("OverrideWindow", "true"),
                    ("LaunchMaximized", "false"),
                    ("MinecraftWinWidth", str(window_size[0])),
                    ("MinecraftWinHeight", str(window_size[1])),
                ]
                if window_size is not None
                else []
            ),
            *memory,
            # Prism 在没有启动任务且所有窗口关闭后退出，见 launcher/Application.cpp 的 Application::controllerFinished。
            # 启动失败时，默认开启的 ShowConsoleOnError 会打开控制台窗口，
            # 见 launcher/LaunchController.cpp 的 LaunchController::onFailed。若不设置以下选项，
            # 无窗口启动失败后，Prism 可能一直运行到工具等待超时。两个选项均依赖 OverrideConsole，
            # 见 launcher/BaseInstance.cpp 中的 BaseInstance::BaseInstance。
            ("OverrideConsole", "true"),
            ("ShowConsole", "false"),
            ("ShowConsoleOnError", "false"),
        ],
    )
    util.write_json(
        instance_dir / "mmc-pack.json",
        {
            "components": [
                {
                    "cachedName": "Minecraft",
                    "important": True,
                    "uid": "net.minecraft",
                    "version": registry.minecraft_version,
                },
                loader_component,
            ],
            "formatVersion": 1,
        },
    )
    return game_dir


def _prism_command_lines(*, required: bool = False) -> list[tuple[int, str]]:
    """获取 Windows 上正在运行的 Prism 进程命令行快照，逻辑与 runner.java_process_command_lines 对 Java 的处理一致。

    指定 required 后，查询失败或结果格式错误时抛出异常，避免误判为没有 Prism 进程。
    """
    if os.name != "nt":
        return []
    script = (
        "Get-CimInstance Win32_Process -Filter \"Name='prismlauncher.exe'\""
        " | Select-Object ProcessId,CommandLine | ConvertTo-Json -Compress"
    )
    try:
        result = util.run(
            ["powershell", "-NoProfile", "-Command", script],
            capture=True,
            check=False,
            timeout=30,
            encoding=util.console_encoding(),
            errors="replace",
        )
    except RuntimeError:
        if required:
            raise
        return []
    text = (result.stdout or "").strip()
    if result.returncode != 0:
        if required:
            raise RuntimeError(f"Prism process query failed with exit code {result.returncode}")
        return []
    if not text:
        return []
    try:
        data = json.loads(text)
    except ValueError as exc:
        if required:
            raise RuntimeError("Prism process query returned malformed JSON") from exc
        return []
    processes = []
    for entry in data if isinstance(data, list) else [data]:
        if not isinstance(entry, dict):
            continue
        pid = entry.get("ProcessId")
        command_line = entry.get("CommandLine")
        if isinstance(pid, int) and isinstance(command_line, str) and command_line:
            processes.append((pid, command_line))
    return processes


def running_prism_pids(
    data_dir: Path,
    *,
    executable: Path | None = None,
    uses_default_data_dir: bool = False,
    required: bool = False,
) -> list[int]:
    """找出使用此启动器档案的 Prism 进程。

    便携版会显式指定数据目录。使用默认档案的已安装版本不带目录参数，
    需按可执行文件路径识别，避免将另一份便携版误认为同一进程。
    """
    needle = str(data_dir).lower().replace("/", "\\").rstrip("\\")
    pattern = re.compile(re.escape(needle) + r"(?![\w.-])")
    processes = _prism_command_lines(required=True) if required else _prism_command_lines()
    if uses_default_data_dir:
        if executable is None:
            raise ValueError("executable is required for Prism's default data directory")
        executable_needle = str(executable).lower().replace("/", "\\")
        executable_pattern = re.compile(r'^"?' + re.escape(executable_needle) + r'"?(?=\s|$)')
        return [
            pid
            for pid, line in processes
            if executable_pattern.match(line.lower().replace("/", "\\").lstrip()) and "--dir" not in line.lower()
        ]
    return [pid for pid, line in processes if pattern.search(line.lower().replace("/", "\\"))]


def prism_command(layout: PrismLayout, *args: str) -> list[str]:
    """生成使用所选 Prism 版本对应账号存储的命令。"""
    command = [str(layout.executable)]
    if not layout.uses_default_data_dir:
        command += ["--dir", str(layout.data_dir)]
    return [*command, *args]


def launch_command(layout: PrismLayout, *, profile: str, world: str | None) -> list[str]:
    """以在线档案 profile 启动实例。若指定 world 则自动进入该世界，始终不传离线参数。"""
    command = prism_command(layout, "--launch", layout.instance_id, "--profile", profile)
    if world:
        command += ["--world", world]
    return command


def supports_launch_flags(exe: Path) -> bool:
    """检查 Prism 帮助是否同时列出指定档案和进入世界所需的两个参数。

    Prism 属于图形界面程序。若未指定打印帮助，Qt 会弹出模态对话框。若指定后仍等待，则通过超时限制等待时间。
    无法运行或未及时响应时不能据此判断版本新旧，须阻止启动。
    """
    try:
        result = util.run(
            [str(exe), "--help"],
            capture=True,
            check=False,
            timeout=30,
            env={**os.environ, "QT_COMMAND_LINE_PARSER_NO_GUI_MESSAGE_BOXES": "1"},
            encoding=util.console_encoding(),
            errors="replace",
        )
    except (OSError, RuntimeError) as exc:
        raise LaunchBlocked(
            f"Prism at {exe} did not answer --help ({exc}). Check that it starts, or set prism.executable in "
            "tools/config.local.json to a prismlauncher.exe that does, then run the command again."
        ) from exc
    text = (result.stdout or "") + (result.stderr or "")
    return "--world" in text and "--profile" in text
