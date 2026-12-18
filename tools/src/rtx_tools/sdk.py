# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""管理运行时 SDK 来源、本地快照和 Packman 暂存。"""

from __future__ import annotations

import datetime as dt
import hashlib
import locale
import os
import re
import shutil
import stat
import struct
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

from . import config as tools_config
from .benchmark import util


def normalize_arch(arch: str) -> str:
    if arch not in {"win64", "arm64"}:
        raise RuntimeError(f"invalid architecture: {arch!r}; expected win64 or arm64")
    return arch


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def parse_local_sdk_source(source: str) -> dict[str, str]:
    keys = ("source", "staged_at_utc", "staged_by")
    key_pattern = "|".join(re.escape(key) for key in keys)
    fields = {}
    for match in re.finditer(rf"(?:^|\s)({key_pattern}):\s*(.*?)(?=(?:\s(?:{key_pattern}):)|$)", source, re.DOTALL):
        fields[match.group(1)] = " ".join(match.group(2).split()).strip()
    return fields


def sdk_source_status(arch: str) -> dict[str, Any]:
    """说明配置的 SDK 来源，并判断暂存副本是否为最新。

    本地 SDK 保留的是当时的快照，不会随 dxvk-remix/_output 自动变化。
    通过比较源目录和暂存目录的 DLL，让命令行及交互式启动器能发现需要刷新的内容。
    """
    arch = normalize_arch(arch)
    sdk_dir = util.PROJECT_DIR / "remix-runtime" / arch
    dll = sdk_dir / "d3d9.dll"
    sentinel = sdk_dir / ".local-sdk-source"
    source_fields: dict[str, str] = {}
    sentinel_error = ""
    if sentinel.exists():
        try:
            source_fields = parse_local_sdk_source(sentinel.read_text(encoding="utf-8", errors="replace"))
        except OSError as exc:
            sentinel_error = str(exc)

    source_text = source_fields.get("source", "")
    source_path = util.project_path(source_text).resolve() if source_text else None
    source_dll = source_path / "d3d9.dll" if source_path else None
    source_path_exists = bool(source_path and source_path.is_dir())
    source_dll_exists = bool(source_dll and source_dll.is_file())
    dll_exists = dll.is_file()
    source_matches_staged: bool | None = None
    comparison_error = ""
    staged_hash = ""
    source_hash = ""

    if sentinel.exists() and source_dll_exists and dll_exists and source_dll is not None:
        try:
            source_hash = file_sha256(source_dll)
            staged_hash = file_sha256(dll)
            source_matches_staged = source_hash == staged_hash
        except OSError as exc:
            comparison_error = str(exc)

    if not sentinel.exists():
        state = "packman-ready" if dll_exists else "packman-missing"
    elif sentinel_error or not source_text:
        state = "local-source-unknown"
    elif not source_dll_exists:
        state = "local-source-missing"
    elif not dll_exists or source_matches_staged is False:
        state = "local-refresh-available"
    elif source_matches_staged is True:
        state = "local-current"
    else:
        state = "local-comparison-unavailable"

    return {
        "arch": arch,
        "sourceType": "local" if sentinel.exists() else "packman",
        "state": state,
        "sdkDir": str(sdk_dir),
        "dll": str(dll),
        "dllExists": dll_exists,
        "sentinel": str(sentinel),
        "sentinelError": sentinel_error,
        "sourcePath": source_text,
        "sourcePathExists": source_path_exists,
        "sourceDll": str(source_dll) if source_dll else "",
        "sourceDllExists": source_dll_exists,
        "sourceMatchesStaged": source_matches_staged,
        "needsRestage": state == "local-refresh-available",
        "canRestage": sentinel.exists() and source_dll_exists,
        "stagedAtUtc": source_fields.get("staged_at_utc", ""),
        "stagedBy": source_fields.get("staged_by", ""),
        "stagedDllSha256Short": staged_hash[:12],
        "sourceDllSha256Short": source_hash[:12],
        "comparisonError": comparison_error,
    }


def default_local_sdk_source() -> Path:
    """返回已配置的本地运行时输出目录，未配置时使用同级检出目录的默认位置。"""
    config = tools_config.load_config()
    return util.project_path(str(config.get("sdk", {}).get("localPath") or "../dxvk-remix/_output"))


def stage_local_sdk(arch: str, source: object = None) -> dict[str, Any]:
    """暂存本地 dxvk 构建，优先复用已记录的来源。"""
    arch = normalize_arch(arch)
    source_text = str(source or "").strip()
    if not source_text:
        current = sdk_source_status(arch)
        source_text = str(current.get("sourcePath") or default_local_sdk_source())
    source_path = util.project_path(source_text).resolve()
    source_dll = source_path / "d3d9.dll"
    if not source_path.is_dir():
        raise RuntimeError(
            f"Local SDK source directory not found: {source_path} ({util.RELATIVE_PATH_BASE}). "
            "Build/install dxvk-remix into _output, or pass --path explicitly."
        )
    if not source_dll.is_file():
        raise RuntimeError(f"Local SDK source does not contain d3d9.dll: {source_dll}")

    # 此处保留暂存目录的原始路径。启用 Packman 时它是目录联接，
    # 若解析为实际目标，比较的将是共享缓存，
    # 而不是即将替换的目录。
    target_dir = (util.PROJECT_DIR / "remix-runtime" / arch).absolute()
    if source_path == target_dir or source_path in target_dir.parents or target_dir in source_path.parents:
        raise RuntimeError(
            f"Local SDK source cannot overlap the staging target: {target_dir}. "
            "Pass the dxvk-remix _output directory instead."
        )

    validate_runtime_arch(source_dll, arch)
    remove_target(target_dir)
    print(f"Copying {source_path} -> {target_dir}")
    shutil.copytree(source_path, target_dir)
    sentinel = target_dir / ".local-sdk-source"
    sentinel.write_text(
        f"source: {source_path}\n"
        f"staged_at_utc: {dt.datetime.now(dt.UTC):%Y-%m-%dT%H:%M:%SZ}\n"
        f"staged_by: {os.environ.get('USERNAME', '')}\n",
        encoding="utf-8",
    )
    return sdk_source_status(arch)


def restage_local_sdk(arch: str) -> dict[str, Any]:
    """依据本地标记文件中记录的路径刷新已暂存的 SDK。"""
    arch = normalize_arch(arch)
    current = sdk_source_status(arch)
    if current["sourceType"] != "local":
        raise RuntimeError(
            f"The {arch} SDK currently uses Packman, so there is no local source to re-stage. "
            "Run 'tools\\rtx.bat sdk local --path PATH' first."
        )
    source = str(current.get("sourcePath") or "")
    if not source:
        raise RuntimeError(
            f"The local SDK sentinel does not record a source path: {current['sentinel']}. "
            "Run 'tools\\rtx.bat sdk local --path PATH' to repair it."
        )
    if not current["sourceDllExists"]:
        raise RuntimeError(
            f"The recorded local SDK source does not contain d3d9.dll: {current['sourceDll']}. "
            "Rebuild/install dxvk-remix or run 'tools\\rtx.bat sdk local --path PATH' with another output."
        )
    return stage_local_sdk(arch, source)


def configured_sdk_auto_restage(config: dict) -> bool:
    """按共享设置 sdk.autoRestage 决定启动时是否重新暂存有变化的本地 dxvk SDK。

    默认开启，保证开发者重新构建 dxvk 并启动后测试的是最新产物。关闭后改为显示警告。
    """
    sdk = config.get("sdk")
    return bool(sdk.get("autoRestage", True)) if isinstance(sdk, dict) else True


def set_sdk_auto_restage(enabled: bool) -> None:
    """将 SDK 自动重新暂存状态保存到本机配置，保留共享默认值。"""
    tools_config.update_local_config({"sdk": {"autoRestage": enabled}})


def validate_runtime_arch(dll: Path, arch: str) -> None:
    """修改已暂存的 SDK 前，先拒绝格式错误或目标架构不符的 DLL。"""
    expected = {"win64": 0x8664, "arm64": 0xAA64}[normalize_arch(arch)]
    with dll.open("rb") as handle:
        if handle.read(2) != b"MZ":
            raise RuntimeError(f"Invalid PE runtime DLL: {dll}")
        handle.seek(0x3C)
        offset = handle.read(4)
        if len(offset) != 4:
            raise RuntimeError(f"Invalid PE runtime DLL: {dll}")
        handle.seek(struct.unpack("<I", offset)[0])
        header = handle.read(6)
    if len(header) != 6 or header[:4] != b"PE\0\0":
        raise RuntimeError(f"Invalid PE runtime DLL: {dll}")
    actual = struct.unpack("<H", header[4:])[0]
    if actual != expected:
        names = {0x8664: "x64 (AMD64)", 0xAA64: "arm64"}
        raise RuntimeError(
            f"d3d9.dll at {dll.parent} is built for {names.get(actual, f'unknown (0x{actual:04X})')}, "
            f"but you requested --arch {arch} ({names[expected]}). "
            "Rebuild dxvk for the correct arch, or pass --path to a different build tree."
        )


def remove_target(path: Path) -> None:
    """移除暂存路径，不遍历目录联接或符号链接的目标。"""
    if path.is_junction():
        path.rmdir()  # 仅移除目录联接本身，绝不删除所指向的缓存。
    elif path.is_symlink():
        path.unlink()
    elif path.is_dir():
        for child in path.iterdir():
            remove_target(child)
        path.rmdir()
    elif path.exists():
        path.chmod(stat.S_IWRITE)
        path.unlink()


def links_to(path: Path, version: str) -> bool:
    """判断路径是否为指向指定版本 Packman 缓存条目的目录联接或符号链接。"""
    if not (path.is_junction() or path.is_symlink()):
        return False
    return version.casefold() in os.readlink(path).casefold()


def pinned_dependency(arch: str) -> ET.Element:
    """可能破坏原有暂存内容的操作开始前，先读取指定的固定版本 SDK 依赖项。"""
    manifest = util.PROJECT_DIR / "packman" / "remix-sdk.packman.xml"
    name = f"remix-sdk-{normalize_arch(arch)}"
    if not manifest.is_file():
        raise RuntimeError(f"Packman manifest not found at {manifest}. Restore the tracked file.")
    root = ET.parse(manifest).getroot()
    dependency = next((dep for dep in root.findall("dependency") if dep.get("name") == name), None)
    if dependency is None:
        raise RuntimeError(f"Dependency '{name}' not found in {manifest}")
    package = dependency.find("package")
    if package is None or not package.get("version"):
        raise RuntimeError(f"Dependency '{name}' has no pinned package version in {manifest}")
    return dependency


def packman_cmd() -> Path:
    """返回仓库随附的 Packman 入口。若当前检出缺少该文件，给出明确错误。"""
    packman = util.PROJECT_DIR / "packman" / "packman.cmd"
    if not packman.is_file():
        raise RuntimeError(f"Packman helper is missing from the checkout: {packman}. Restore the tracked file.")
    return packman


def pull_packman_dependency(dependency: ET.Element, manifest_dir: Path, *, remote: str | None = None) -> None:
    """拉取一个依赖项，按原始清单所在位置解析 linkPath。"""
    packman = packman_cmd()
    link_path = dependency.get("linkPath")
    if link_path:
        # 目录联接归 Packman 管理，不要将其解析为缓存目标路径。
        dependency.set("linkPath", os.path.abspath(manifest_dir / link_path).replace("\\", "/"))
    project = ET.Element("project", toolsVersion="7.6")
    project.append(dependency)
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="utf-8", dir=util.PROJECT_DIR, prefix=".packman-fetch-", suffix=".tmp.xml", delete=False
    ) as handle:
        temporary_manifest = Path(handle.name)
        ET.ElementTree(project).write(handle, encoding="unicode")
    try:
        args = [str(packman), "pull", str(temporary_manifest), "-p", "windows-x86_64"]
        if remote:
            args.extend(["-r", remote])
        util.run(args, cwd=util.PROJECT_DIR, encoding=locale.getencoding())
    finally:
        temporary_manifest.unlink(missing_ok=True)


def fetch_sdk(arch: str) -> None:
    """获取单一架构的固定版本运行时，不覆盖已有本地替代版本。"""
    arch = normalize_arch(arch)
    sentinel = util.PROJECT_DIR / "remix-runtime" / arch / ".local-sdk-source"
    if sentinel.exists():
        raise RuntimeError(
            f"remix-sdk-{arch} was staged from a local source:\n{sentinel.read_text(encoding='utf-8').rstrip()}\n"
            f"Refusing to overwrite. To switch back, run: tools\\rtx.bat sdk packman --arch {arch}"
        )
    dependency = pinned_dependency(arch)
    print(f"Pulling remix-sdk-{arch} -> {util.PROJECT_DIR / 'remix-runtime' / arch}")
    pull_packman_dependency(dependency, util.PROJECT_DIR / "packman")


def stage_packman_sdk(arch: str, *, force: bool = False) -> dict[str, Any]:
    """恢复固定版本的运行时。只有明确要求时才丢弃本地替代版本。"""
    arch = normalize_arch(arch)
    dependency = pinned_dependency(arch)
    package = dependency.find("package")
    assert package is not None
    version = package.attrib["version"]
    target = util.PROJECT_DIR / "remix-runtime" / arch
    if not force and not (target / ".local-sdk-source").exists() and links_to(target, version):
        print(f"Already on packman SDK for {arch} - nothing to do.")
        return sdk_source_status(arch)
    remove_target(target)
    fetch_sdk(arch)
    return sdk_source_status(arch)
