# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""验证开发工具批处理入口会在缺少 uv 时安装它并运行命令行模块。"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="rtx.bat runs under cmd")

RTX_BAT = util.TOOLS_DIR / "rtx.bat"
# 模拟 uv，记录批处理启动时传入的模块路径。
STUB_UV = b'@echo off\r\n>"%~dp0module-path.txt" echo [%PSModulePath%]\r\n'


def test_a_powershell_7_module_path_does_not_reach_what_rtx_bat_starts(tmp_path: Path):
    tools = tmp_path / "tools"
    tools.mkdir()
    shutil.copy(RTX_BAT, tools / "rtx.bat")
    stub = tmp_path / "bin"
    stub.mkdir()
    (stub / "uv.cmd").write_bytes(STUB_UV)
    env = os.environ.copy()
    env["PATH"] = os.pathsep.join([str(stub), os.environ["PATH"]])
    env["PSMODULEPATH"] = str(tmp_path / "PowerShell 7 modules")

    result = subprocess.run(
        ["cmd", "/c", str(tools / "rtx.bat"), "--help"],
        capture_output=True,
        encoding="utf-8",
        errors="replace",
        env=env,
        check=False,
    )

    assert result.returncode == 0, result.stdout + result.stderr
    assert (stub / "module-path.txt").read_text(encoding="ascii").strip() == "[]"
