# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""验证 install.bat 通过 Windows PowerShell 启动安装向导。"""

import os
import shutil
import subprocess
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="install.bat runs under cmd and Windows PowerShell")

INSTALL_BAT = util.PROJECT_DIR / "packaging" / "install.bat"
# 模拟 PowerShell 7 自带的实用工具模块，重现不同版本模块路径之间的干扰。
SHADOW_MANIFEST = (
    "@{ ModuleVersion = '7.0.0.0'; CompatiblePSEditions = @('Core'); FunctionsToExport = @('Get-FileHash') }"
)
# 无法解析 Get-FileHash 时以状态码 1 退出，使模块路径错误可被检测。
STUB_INSTALLER = "Get-Command Get-FileHash -ErrorAction Stop | Out-Null\nexit 3\n"


def test_a_powershell_7_module_path_does_not_reach_windows_powershell(tmp_path: Path):
    shadow = tmp_path / "shadow" / "Microsoft.PowerShell.Utility"
    shadow.mkdir(parents=True)
    (shadow / "Microsoft.PowerShell.Utility.psd1").write_text(SHADOW_MANIFEST, encoding="ascii")
    launcher = tmp_path / "launcher"
    launcher.mkdir()
    shutil.copy(INSTALL_BAT, launcher / "install.bat")
    (launcher / "installer.ps1").write_text(STUB_INSTALLER, encoding="ascii")
    env = os.environ.copy()
    env["PSMODULEPATH"] = os.pathsep.join([str(shadow.parent), os.environ.get("PSMODULEPATH", "")])

    result = subprocess.run(
        ["cmd", "/c", str(launcher / "install.bat")],
        capture_output=True,
        encoding="utf-8",
        errors="replace",
        env=env,
        check=False,
    )

    assert result.returncode == 3, result.stdout + result.stderr
