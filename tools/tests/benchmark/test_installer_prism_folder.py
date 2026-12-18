# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

"""模拟自动探测无法找到的 Prism 安装，例如放在自定义目录的便携版。"""

import os
import re
import subprocess
from pathlib import Path

import pytest

from rtx_tools.benchmark import util

pytestmark = pytest.mark.skipif(os.name != "nt", reason="Windows PowerShell runs the installer")

INSTALLER = util.PROJECT_DIR / "packaging" / "installer.ps1"
INSTANCE_NAME = "NVIDIA RTX Remix for Minecraft"
ANSI = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
# 只加载安装器常量和函数，不执行入口。
HARNESS = r"""
param([string]$Installer, [string]$Loaded, [string]$Action, [string]$Choice, [string]$DataDir, [switch]$Ms)
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
$entryPoint = $ast.EndBlock.Statements[-1]
if ($entryPoint -isnot [System.Management.Automation.Language.TryStatementAst]) {
    throw 'installer.ps1 no longer ends with its entry point'
}
$start = $ast.ParamBlock.Extent.EndOffset
$body = $ast.Extent.Text.Substring($start, $entryPoint.Extent.StartOffset - $start)
[IO.File]::WriteAllText($Loaded, $body, [Text.UTF8Encoding]::new($true))
. $Loaded
$script:answers = [Collections.Queue]::new([string[]]("$env:PRISM_TEST_ANSWERS" -split '\|'))
function Read-Host {
    $answer = $script:answers.Dequeue()
    Write-Host "Answered: $answer"
    return $answer
}
function Invoke-Menu {
    param([string]$Title, [array]$Items, [string]$Footer)
    foreach ($item in $Items) { Write-Host "Option: $($item.Label) | $($item.Hint)" }
    return $Choice
}
function Start-Process {
    param([string]$FilePath, [string]$ArgumentList, [string]$WorkingDirectory, [string]$RedirectStandardOutput,
          [string]$RedirectStandardError)
    Write-Host "Started: $FilePath $ArgumentList"
}
switch ($Action) {
    'Ask' {
        $state = [pscustomobject]@{ HasPrism = $false; HasMs = $Ms.IsPresent; PrismDataDir = $null }
        try {
            Write-Host "Picked: $(Select-Launcher -State $state)"
            Write-Host "Prism data: $($state.PrismDataDir)"
        } catch {
            Write-Host "Threw: $($_.Exception.Message)"
        }
    }
    'Install' {
        $state = [pscustomobject]@{ HasPrism = $false; HasMs = $false; PrismDataDir = $null }
        $null = Select-Launcher -State $state
        Write-Host "Recorded before the instance: $(Test-Path -LiteralPath $script:PRISM_DATA_DIR_RECORD)"
        try {
            $null = Initialize-Prism -State $state -Unattended -ModLoader Fabric
        } catch {
            Write-Host "Threw: $($_.Exception.Message)"
        }
    }
    'Detect' { Write-Host "Detected: $((Get-LauncherState).PrismDataDir)" }
    'Start' { Start-InstalledLauncher -Launcher Prism -PrismDataDir $DataDir }
    'RemoveInstance' { Remove-PrismInstance -DataDir $DataDir }
    default { throw "Unknown action: $Action" }
}
"""


def run_harness(tmp_path: Path, *arguments: str, answers: str = "", path: Path | None = None) -> list[str]:
    harness = tmp_path / "harness.ps1"
    harness.write_text(HARNESS, encoding="ascii")
    env = {
        **os.environ,
        "LOCALAPPDATA": str(tmp_path / "LocalAppData"),
        "APPDATA": str(tmp_path / "AppData"),
        "PRISM_TEST_ANSWERS": answers,
    }
    if path is not None:
        env["PATH"] = f"{path}{os.pathsep}{os.environ['PATH']}"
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
    result = subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", check=False, env=env)
    assert result.returncode == 0, result.stdout + result.stderr
    assert not result.stderr
    return ANSI.sub("", result.stdout).splitlines()


def ask(tmp_path: Path, answers: str, *, ms: bool = False) -> list[str]:
    """在启动器选择步骤选择玩家自己的 Prism，再输入目录。"""
    return run_harness(tmp_path, "-Action", "Ask", "-Choice", "OwnPrism", *(["-Ms"] if ms else []), answers=answers)


def install(tmp_path: Path, folder: Path) -> list[str]:
    """选择指定文件夹中的现有 Prism，继续验证后续操作。"""
    return run_harness(tmp_path, "-Action", "Install", "-Choice", "OwnPrism", answers=str(folder))


def portable_prism(folder: Path) -> Path:
    """按 Windows 发行包解压后的结构创建 Prism 便携版，包含程序与便携标记。"""
    folder.mkdir(parents=True)
    (folder / "prismlauncher.exe").write_bytes(b"")
    (folder / "portable.txt").write_bytes(b"")
    return folder


def record_path(tmp_path: Path) -> Path:
    return tmp_path / "LocalAppData" / "RtxRemixMinecraft" / "prism-data-dir.txt"


@pytest.mark.parametrize("ms", [False, True])
def test_without_a_detected_prism_the_launcher_question_offers_one_the_player_has(tmp_path: Path, ms: bool):
    output = run_harness(tmp_path, "-Action", "Ask", "-Choice", "Prism", *(["-Ms"] if ms else []))
    assert any(line.startswith("Option: 使用已有的 Prism |") for line in output)
    assert "Picked: Prism" in output
    assert not record_path(tmp_path).exists()


@pytest.mark.parametrize("answer", ["{folder}", '"{folder}\\prismlauncher.exe"'], ids=["folder", "copied-path"])
def test_the_prism_the_player_names_is_used_without_being_recorded(tmp_path: Path, answer: str):
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    output = ask(tmp_path, answer.format(folder=folder))
    assert "Picked: Prism" in output
    assert f"Prism data: {folder}" in output
    # 实例安装之前操作仍可能取消或失败，不能提前写入安装记录。
    assert not record_path(tmp_path).exists()
    assert f"Detected: {folder}" not in run_harness(tmp_path, "-Action", "Detect")


def test_later_runs_detect_the_named_prism_once_the_instance_is_in_it(tmp_path: Path):
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    output = install(tmp_path, folder)
    assert "Recorded before the instance: False" in output
    assert not any(line.startswith("Threw: ") for line in output)
    assert (folder / "instances" / INSTANCE_NAME / "instance.cfg").is_file()
    assert record_path(tmp_path).read_text(encoding="utf-8") == str(folder)
    assert f"Detected: {folder}" in run_harness(tmp_path, "-Action", "Detect")


def test_a_named_prism_the_instance_cannot_be_created_in_is_not_recorded(tmp_path: Path):
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    # 用普通文件占据原本应为实例目录的位置。
    (folder / "instances").write_bytes(b"")
    install(tmp_path, folder)
    assert not record_path(tmp_path).exists()
    assert f"Detected: {folder}" not in run_harness(tmp_path, "-Action", "Detect")


@pytest.mark.parametrize(
    ("files", "appdata"),
    [
        (["prismlauncher.exe", "portable.txt"], False),
        (["prismlauncher.exe"], True),
        (["prismlauncher.cfg"], False),
    ],
    ids=["portable-copy", "installed-program", "data-folder"],
)
def test_the_data_folder_is_where_that_prism_keeps_its_data(tmp_path: Path, files: list[str], appdata: bool):
    folder = tmp_path / "Prism"
    folder.mkdir()
    for name in files:
        (folder / name).write_bytes(b"")
    data = tmp_path / "AppData" / "PrismLauncher" if appdata else folder
    assert f"Prism data: {data}" in ask(tmp_path, str(folder))


def test_a_folder_without_prism_is_refused_until_the_player_names_one(tmp_path: Path):
    empty = tmp_path / "Downloads"
    empty.mkdir()
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    # 输入含非法字符时应返回可读提示，避免直接显示 PowerShell 异常。
    invalid = "C:\\Games\\<Prism>"
    output = ask(tmp_path, f"{empty}|{invalid}|{folder}")
    assert any(line.endswith(f"未找到 prismlauncher.exe 或 prismlauncher.cfg，目录为 {empty}") for line in output)
    assert any(line.endswith(f"未找到 prismlauncher.exe 或 prismlauncher.cfg，目录为 {invalid}") for line in output)
    assert f"Prism data: {folder}" in output


@pytest.mark.parametrize("ms", [False, True])
def test_an_empty_answer_cancels_without_recording_a_prism(tmp_path: Path, ms: bool):
    assert "Threw: Cancelled by user." in ask(tmp_path, "", ms=ms)
    assert not record_path(tmp_path).exists()


def test_a_recorded_prism_whose_folder_is_gone_is_not_detected(tmp_path: Path):
    gone = tmp_path / "Deleted Prism"
    record = record_path(tmp_path)
    record.parent.mkdir(parents=True)
    record.write_text(str(gone), encoding="utf-8")
    assert f"Detected: {gone}" not in run_harness(tmp_path, "-Action", "Detect")


def test_a_portable_prism_found_on_the_path_keeps_its_data_beside_it(tmp_path: Path):
    folder = portable_prism(tmp_path / "Tools" / "Prism Launcher")
    assert f"Detected: {folder}" in run_harness(tmp_path, "-Action", "Detect", path=folder)


def test_a_portable_prism_starts_from_its_own_folder_without_a_data_dir_argument(tmp_path: Path):
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    output = run_harness(tmp_path, "-Action", "Start", "-DataDir", str(folder))
    started = [line for line in output if line.startswith("Started: ")]
    assert started == [f'Started: explorer.exe "{folder / "prismlauncher.exe"}"']


@pytest.mark.parametrize("recorded", [True, False], ids=["recorded-prism", "other-prism"])
def test_removing_the_instance_forgets_the_prism_recorded_for_it(tmp_path: Path, recorded: bool):
    folder = portable_prism(tmp_path / "Games" / "Prism Launcher")
    other = portable_prism(tmp_path / "Other Prism")
    record = record_path(tmp_path)
    record.parent.mkdir(parents=True)
    record.write_text(str(folder), encoding="utf-8")
    target = folder if recorded else other
    instance = target / "instances" / INSTANCE_NAME
    instance.mkdir(parents=True)
    run_harness(tmp_path, "-Action", "RemoveInstance", "-DataDir", str(target))
    assert not instance.exists()
    assert record.exists() is not recorded
