# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""将已构建的开发版模组安装到现有加载器游戏目录。"""

from __future__ import annotations

import os
import shutil
import zipfile
from pathlib import Path

from . import loader_registry
from .benchmark import util

# 模组从 <gameDir>/textures/ 加载的运行时纹理。每次拉取后 build.gradle 也检查这些文件。
RUNTIME_TEXTURE_FILES = ("overcast_thunderstorm_bc6u.dds",)
OBSOLETE_RUNTIME_TEXTURE_FILES = ("water_normals_flipbook.dds",)


def development_mod_jar(project_dir: Path, mod_loader: str) -> Path | None:
    """选定加载器最新的可运行开发版 JAR。"""
    registry_dir = project_dir if (project_dir / loader_registry.MANIFEST_NAME).is_file() else None
    loader = loader_registry.load_registry(registry_dir).get(mod_loader)
    directory = loader.project_path(project_dir, loader.development_jar_dir)
    pattern = loader.development_jar_pattern
    jars = [jar for jar in directory.glob(pattern) if jar.is_file() and "-sources" not in jar.name.lower()]
    return max(jars, key=lambda jar: jar.stat().st_mtime_ns, default=None)


def packaged_mod_jar(project_dir: Path, mod_loader: str, arch: str) -> Path | None:
    """优先使用本地单架构 JAR，缺失时回退到通用发行版。"""
    registry_dir = project_dir if (project_dir / loader_registry.MANIFEST_NAME).is_file() else None
    registry = loader_registry.load_registry(registry_dir)
    loader = registry.get(mod_loader)
    normalized_arch = arch.lower()
    if normalized_arch not in registry.architectures:
        return None
    directory = loader.project_path(project_dir, loader.packaged_jar_dir)
    for variant in (normalized_arch, "universal"):
        pattern = loader.packaged_jar_pattern
        if variant == "universal":
            pattern = pattern.replace("-{architecture}", "")
        name = pattern.format(
            modVersion=registry.mod_version,
            minecraftVersion=registry.minecraft_version,
            architecture=variant,
        )
        candidate = directory / name
        if candidate.is_file():
            return candidate
    return None


def _install_mod_jar(mod_jar: Path, game_dir: Path, installed_name: str) -> Path:
    mods = game_dir / "mods"
    mods.mkdir(parents=True, exist_ok=True)
    target = mods / installed_name
    staged = target.with_name(target.name + ".new")
    staged.unlink(missing_ok=True)
    shutil.copy2(mod_jar, staged)
    previous = [jar for jar in mods.glob("rtx-remix-renderer*.jar") if jar.is_file()]
    rollbacks: list[tuple[Path, Path]] = []
    installed = False
    try:
        for index, jar in enumerate(previous):
            rollback = jar.with_name(f"{jar.name}.rollback-{index}")
            rollback.unlink(missing_ok=True)
            jar.replace(rollback)
            rollbacks.append((jar, rollback))
        staged.replace(target)
        installed = True
    except OSError:
        if installed:
            target.unlink(missing_ok=True)
        for original, rollback in reversed(rollbacks):
            if rollback.exists():
                rollback.replace(original)
        staged.unlink(missing_ok=True)
        raise
    for _, rollback in rollbacks:
        rollback.unlink(missing_ok=True)
    return target


def _migrate_resource_packs(
    project_dir: Path,
    game_dir: Path,
    loader: loader_registry.Loader,
) -> bool:
    migration = util.run(
        [
            "powershell",
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            project_dir / "packaging" / "migrate_resource_packs.ps1",
            "-McDir",
            game_dir,
            "-LegacyPackName",
            "rtx-remix-labpbr",
            "-ModLoader",
            loader.display_name,
        ],
        cwd=project_dir,
        check=False,
    )
    if migration.returncode != 0:
        print(f"ERROR: resource-pack migration failed ({migration.returncode}).")
        return False
    return True


def install_packaged_build(
    project_dir: Path,
    *,
    game_dir: Path,
    arch: str,
    mod_loader: str,
) -> int:
    """安装自包含发行版 JAR，并在启动时强制提取其运行时。"""
    registry_dir = project_dir if (project_dir / loader_registry.MANIFEST_NAME).is_file() else None
    registry = loader_registry.load_registry(registry_dir)
    loader = registry.get(mod_loader)
    mod_jar = packaged_mod_jar(project_dir, mod_loader, arch)
    if mod_jar is None:
        print(
            f"ERROR: no packaged {loader.display_name} JAR compatible with {arch} matching "
            f"{loader.packaged_jar_dir}/{loader.packaged_jar_pattern}."
        )
        return 1
    required_runtime = f"native/remix-sdk-{arch}/d3d9.dll"
    with zipfile.ZipFile(mod_jar) as archive:
        names = set(archive.namelist())
    if required_runtime not in names or "native/rtx.conf" not in names:
        print(f'ERROR: packaged JAR "{mod_jar}" is not self-contained for {arch}.')
        return 1
    _install_mod_jar(mod_jar, game_dir, loader.installed_jar)
    if not _migrate_resource_packs(project_dir, game_dir, loader):
        return 1
    (game_dir / ".rtx-remix-version").unlink(missing_ok=True)
    print(f"Packaged mod jar: {mod_jar}")
    print(f"Installed to {game_dir}")
    return 0


def runtime_source(project_dir: Path, arch: str) -> Path:
    """获取安装流程使用的运行时目录，相对覆盖路径从当前仓库根目录起算。"""
    return (project_dir / (os.environ.get("REMIX_BUILD") or f"remix-runtime/{arch}")).absolute()


def _stage_runtime(source: Path, bridge: Path, destination: Path, arch: str) -> None:
    # 游戏目录可能指向共享 SDK 缓存。读取标记前先解除目录链接，
    # 保证即使 SDK 未改变也能为当前游戏目录提供独立的桥接库副本。
    if destination.is_junction():
        destination.rmdir()
    elif destination.is_symlink():
        destination.unlink()

    marker = destination / ".install-marker"
    stamp = (source / "d3d9.dll").stat()
    marker_value = f"{arch};{source};{stamp.st_size} {stamp.st_mtime_ns}"
    current = marker.read_bytes().split(b"\n", 1)[0].rstrip(b"\r") if marker.is_file() else b""
    if not os.environ.get("REMIX_FORCE_SDK_COPY") and current == marker_value.encode("utf-8"):
        print(f"remix-sdk already staged for {arch} from {source}; skipping SDK copy.")
    else:
        if destination.exists():
            shutil.rmtree(destination)
        shutil.copytree(source, destination)
        marker.write_text(marker_value + "\n", encoding="utf-8")
    shutil.copy2(bridge, destination / "remixbridge.dll")


def install_development_build(
    project_dir: Path,
    *,
    game_dir: Path | None = None,
    arch: str | None = None,
    mod_loader: str | None = None,
    mod_jar: Path | None = None,
) -> int:
    """暂存已有构建产物，缺少前置条件或迁移失败时返回 1。

    游戏目录及 REMIX_BUILD 的相对路径都以当前仓库根目录为基准。
    此步骤不会构建模组、安装 Fabric、启用用户资源包或启动游戏。文件系统错误交由命令行的错误处理逻辑处理。
    """
    selected_arch = arch or os.environ.get("REMIX_ARCH")
    if not selected_arch:
        selected_arch = "arm64" if os.environ.get("PROCESSOR_ARCHITECTURE", "").lower() == "arm64" else "win64"
    if selected_arch.lower() not in {"win64", "arm64"}:
        print(f'ERROR: REMIX_ARCH must be win64 or arm64, got "{selected_arch}".')
        return 1
    selected_arch = selected_arch.lower()
    registry = loader_registry.load_registry()
    selected_loader = mod_loader or registry.default_id
    loader = registry.get(selected_loader)
    target_args = " ".join(registry.gradle_arguments(loader.id))

    if game_dir is None:
        appdata = os.environ.get("APPDATA")
        if not appdata:
            print("ERROR: APPDATA is not set; pass --game-dir DIR.")
            return 1
        game_dir = Path(appdata) / ".minecraft"
    game_dir = (project_dir / game_dir).absolute()
    source = runtime_source(project_dir, selected_arch)
    bridge = project_dir / "build" / "native" / selected_arch / "remixbridge.dll"
    if not (source / "d3d9.dll").is_file():
        print(f'ERROR: d3d9.dll not found in "{source}".')
        print(f"       Stage one with tools\\rtx.bat sdk local <runtime dir> --arch {selected_arch}.")
        return 1
    if not bridge.is_file():
        task = "compileNativeArm64" if selected_arch == "arm64" else "compileNativeWin64"
        print(f'ERROR: JNI bridge not found at "{bridge}".')
        print(f"       Build it with .\\gradlew.bat {task} {target_args}.")
        return 1
    if mod_jar is None:
        mod_jar = development_mod_jar(project_dir, selected_loader)
    if mod_jar is None:
        print(
            f"ERROR: no {loader.display_name} mod jar matching "
            f"{loader.development_jar_dir}/{loader.development_jar_pattern}."
        )
        return 1
    textures = project_dir / "remix-runtime" / "textures"
    if not textures.is_dir():
        print(f'ERROR: runtime textures not found at "{textures}".')
        print(f"       Pull them with .\\gradlew.bat fetchRuntimeTextures {target_args}.")
        return 1
    unusable = [
        name
        for name in RUNTIME_TEXTURE_FILES
        if not (textures / name).is_file() or (textures / name).stat().st_size == 0
    ]
    if unusable:
        print(f'ERROR: runtime textures at "{textures}" are missing or empty: {", ".join(unusable)}.')
        print(
            f"       Run .\\gradlew.bat fetchRuntimeTextures {target_args}; "
            "when it reports the same files, delete the folder it"
        )
        print("       names and run it again, and Packman downloads the package afresh.")
        return 1

    _install_mod_jar(mod_jar, game_dir, loader.installed_jar)

    _stage_runtime(source, bridge, game_dir / "remix-sdk", selected_arch)
    packaging = project_dir / "packaging"
    shutil.copy2(packaging / "rtx.conf", game_dir / "rtx.conf")
    # 更新随包提供的配置，保留作者另行创建的文件。
    shutil.copytree(packaging / "rtx-remix", game_dir / "rtx-remix", dirs_exist_ok=True)
    installed_textures = game_dir / "textures"
    installed_textures.mkdir(parents=True, exist_ok=True)
    for name in OBSOLETE_RUNTIME_TEXTURE_FILES:
        obsolete = installed_textures / name
        if obsolete.is_file():
            obsolete.unlink()
            print(f"Removed obsolete runtime texture {obsolete}")
    for name in RUNTIME_TEXTURE_FILES:
        shutil.copy2(textures / name, installed_textures / name)
    if not _migrate_resource_packs(project_dir, game_dir, loader):
        return 1
    print(f"Mod jar: {mod_jar}")
    print(f"Runtime: {source} [{selected_arch}]")
    print(f"Installed to {game_dir}")
    return 0
