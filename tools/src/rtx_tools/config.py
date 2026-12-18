# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""共享默认配置和本机配置。"""

from __future__ import annotations

import copy
import json
import os
from pathlib import Path
from typing import Any

from . import loader_registry
from .benchmark import util


def merge_config(base: dict, override: dict) -> dict:
    merged = copy.deepcopy(base)
    for key, value in override.items():
        if isinstance(value, dict) and isinstance(merged.get(key), dict):
            merged[key] = merge_config(merged[key], value)
        else:
            merged[key] = copy.deepcopy(value)
    return merged


# 这些键共同描述固定版本的软件包。
# 若某层指定了不同的世界或美术资源包，应从头设置版本，避免继承下层信息。
PIN_KEYS = {"world": ("version", "camera", "package"), "resourcePack": ("version", "package")}


def merge_layer(base: dict, layer: dict) -> dict:
    """把一层配置合并到另一层之上，保留每份测试资源的完整固定版本信息。"""
    base = dict(base)
    for key, pin_keys in PIN_KEYS.items():
        pin, selection = base.get(key), layer.get(key)
        if not isinstance(pin, dict) or not isinstance(selection, dict):
            continue
        # 比较前去除名称两端的空白，与固定版本查询保持一致。
        if "name" in selection and str(selection["name"] or "").strip() != str(pin.get("name") or "").strip():
            base[key] = {setting: value for setting, value in pin.items() if setting not in pin_keys}
    return merge_config(base, layer)


def local_config_path() -> Path:
    return util.SHARED_CONFIG_PATH.with_name("config.local.json")


def _read_config(path: Path, *, optional: bool = False) -> dict:
    if optional and not path.exists():
        return {}
    try:
        value = json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError) as exc:
        raise RuntimeError(f"Cannot read configuration {path}: {exc}") from exc
    if not isinstance(value, dict):
        raise RuntimeError(f"Configuration {path} must contain a JSON object")
    return value


def load_config() -> dict:
    """依次合并共享配置、基准测试配置和本机配置。"""
    local = _read_config(local_config_path(), optional=True)
    config = merge_layer(
        _read_config(util.SHARED_CONFIG_PATH),
        _read_config(util.BENCHMARK_DIR / "config.json"),
    )
    return merge_layer(config, local)


def update_local_config(override: dict) -> None:
    path = local_config_path()
    util.write_json(path, merge_config(_read_config(path, optional=True), override))


def require_setting(config: dict, key: str) -> str:
    value: Any = config
    for part in key.split("."):
        value = value.get(part) if isinstance(value, dict) else None
    if not isinstance(value, str) or not value.strip():
        raise RuntimeError(f"Missing setting '{key}'. Set it in tools/config.local.json.")
    return value.strip()


_RUNTIME_MOD_LOADER: str | None = None


def set_runtime_mod_loader(value: str | None) -> None:
    """仅为当前进程设置命令行显式指定的加载器，不修改配置文件。"""
    global _RUNTIME_MOD_LOADER
    _RUNTIME_MOD_LOADER = value


def mod_loader(config: dict) -> str:
    """按命令行、环境变量、合并配置和清单默认值的优先顺序选取加载器。"""
    registry = loader_registry.load_registry()
    value = (
        str(
            _RUNTIME_MOD_LOADER
            if _RUNTIME_MOD_LOADER is not None
            else os.environ.get("RTXREMIX_MOD_LOADER", config.get("modLoader", registry.default_id))
        )
        .strip()
        .lower()
    )
    try:
        return registry.get(value).id
    except loader_registry.ManifestError as exc:
        raise RuntimeError(f"modLoader must name a loader from project-state.json, got {value!r}: {exc}") from exc
