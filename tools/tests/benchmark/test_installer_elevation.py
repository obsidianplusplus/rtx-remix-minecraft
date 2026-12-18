# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""在 Windows PowerShell 下验证安装器是否允许以当前管理员身份继续。"""

import os
import re
import subprocess
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="Windows PowerShell runs the installer")

INSTALLER = util.PROJECT_DIR / "packaging" / "installer.ps1"
ANSI = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
# 测试 Windows 可以解析的本地服务账号和没有对应账号的安全标识符。
NAMED_ACCOUNT = "S-1-5-19"
UNKNOWN_ACCOUNT = "S-1-5-21-1000000000-1000000000-1000000000-1001"
# 只加载安装器的常量与函数，跳过脚本入口。
HARNESS = r"""
param([string]$Installer, [string]$Loaded, [string]$Action, [switch]$Elevated, [string]$Desktop)
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
$entryPoint = $ast.EndBlock.Statements[-1]
if ($entryPoint -isnot [System.Management.Automation.Language.TryStatementAst]) {
    throw 'installer.ps1 no longer ends with its entry point'
}
$start = $ast.ParamBlock.Extent.EndOffset
$body = $ast.Extent.Text.Substring($start, $entryPoint.Extent.StartOffset - $start)
[IO.File]::WriteAllText($Loaded, $body, [Text.UTF8Encoding]::new($true))
. $Loaded
$self = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
switch ($Action) {
    'Check' {
        function Test-Elevated { return $Elevated.IsPresent }
        function Get-DesktopUserSid {
            switch ($Desktop) {
                'Self' { return $self }
                'None' { return $null }
                default { return $Desktop }
            }
        }
        function Write-Err { param([string]$Msg) Write-Host "Error: $Msg" }
        $allowed = Test-ElevationAllowed
        Write-Host "Allowed: $allowed"
    }
    'Desktop' {
        Write-Host "Desktop: $(Get-DesktopUserSid)"
        Write-Host "Self: $self"
    }
    default { throw "Unknown action: $Action" }
}
"""


def run_harness(tmp_path: Path, *arguments: str) -> list[str]:
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")
    command = [
        "powershell",
        "-NoProfile",
        "-NonInteractive",
        "-ExecutionPolicy",
        "Bypass",
        "-File",
        str(harness),
        "-Installer",
        str(INSTALLER),
        "-Loaded",
        str(tmp_path / "installer-functions.ps1"),
        *arguments,
    ]
    result = subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False)
    assert result.returncode == 0, result.stdout + result.stderr
    assert not result.stderr
    return ANSI.sub("", result.stdout).splitlines()


def check(tmp_path: Path, desktop: str, *, elevated: bool = True) -> tuple[list[str], str]:
    """返回桌面用户与提权用户组合触发的权限检查错误。"""
    output = run_harness(tmp_path, "-Action", "Check", *(["-Elevated"] if elevated else []), "-Desktop", desktop)
    errors = [line.removeprefix("Error: ") for line in output if line.startswith("Error: ")]
    allowed = next(line.removeprefix("Allowed: ") for line in output if line.startswith("Allowed: "))
    return errors, allowed


@pytest.mark.parametrize("desktop", ["Self", "None", UNKNOWN_ACCOUNT])
def test_without_administrator_rights_the_installer_goes_on(tmp_path: Path, desktop: str):
    assert check(tmp_path, desktop, elevated=False) == ([], "True")


def test_administrator_rights_as_the_account_signed_in_to_the_desktop_are_allowed(tmp_path: Path):
    # 模拟关闭用户账户控制或使用内置管理员账户的情形。
    assert check(tmp_path, "Self") == ([], "True")


@pytest.mark.parametrize(
    ("desktop", "first"),
    [
        # 本地服务账号的名称可能被系统翻译，只校验域名和用户名的组合形式。
        (NAMED_ACCOUNT, r"The installer is running as .+, not as .+\\.+, the account signed in to this desktop\."),
        (UNKNOWN_ACCOUNT, r"The installer is running as .+, not as the account signed in to this desktop\."),
    ],
    ids=["named", "unknown-name"],
)
def test_administrator_rights_as_another_account_are_refused(tmp_path: Path, desktop: str, first: str):
    errors, allowed = check(tmp_path, desktop)
    assert allowed == "False"
    assert re.fullmatch(first, errors[0]), errors
    assert "start install.bat by double-clicking it" in errors[1]


def test_administrator_rights_are_refused_when_the_desktop_account_is_unknown(tmp_path: Path):
    errors, allowed = check(tmp_path, "None")
    assert allowed == "False"
    assert errors[0] == (
        "The installer is running as administrator and cannot tell which account is signed in to this desktop."
    )
    # 验证默认以管理员权限启动程序的电脑上给出的操作提示。
    assert errors[-1] == f'  runas /trustlevel:0x20000 "{tmp_path / "install.bat"}"'


def test_the_desktop_account_is_the_owner_of_this_sessions_explorer(tmp_path: Path):
    output = run_harness(tmp_path, "-Action", "Desktop")
    desktop = output[0].removeprefix("Desktop: ")
    if not desktop:
        pytest.skip("no Explorer runs in this session, as on a CI runner")
    assert desktop == output[1].removeprefix("Self: ")
