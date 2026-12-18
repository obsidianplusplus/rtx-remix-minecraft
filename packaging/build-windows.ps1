# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

[CmdletBinding()]
param([ValidateSet('win64', 'arm64')] [string]$Arch = 'win64')

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$manifest = Get-Content -LiteralPath (Join-Path $root 'project-state.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$manifestHash = (Get-FileHash -LiteralPath (Join-Path $root 'project-state.json')).Hash
$files = [ordered]@{}
$wrapper = Join-Path $root 'gradlew.bat'

# 每个版本都由 Gradle 单独解析。任一加载器的构建或测试失败时保留上次安装包。
Push-Location -LiteralPath $root
try {
    foreach ($target in $manifest.versions.PSObject.Properties) {
        $game = $target.Name
        $tasks = @('build', 'verifyInstallerThinJar')
        if ($game -eq $manifest.defaultMinecraftVersion) {
            $tasks += 'stageWindowsRuntime'
            if ($Arch -eq 'win64' -and $env:PROCESSOR_ARCHITECTURE -eq 'AMD64') {
                $defaultLoader = $target.Value.defaultLoader
                $tasks += "$($target.Value.loaders.$defaultLoader.projectPath):verifyInstanceChain"
            }
        }
        & $wrapper "-PmcVersion=$game" "-Parch=$Arch" @tasks
        if ($LASTEXITCODE -ne 0) { throw "Minecraft $game 构建失败。" }
        foreach ($loader in $target.Value.loaders.PSObject.Properties) {
            $name = "$($manifest.mod.id)-$($manifest.mod.version)-mc$game-$($loader.Name)-thin.jar"
            $files["components/$game/$($loader.Name)/$name"] = Join-Path $root "$($loader.Value.module)/build/installer-components/$name"
        }
    }
} finally {
    Pop-Location
}

function Add-InstallerTree([string] $Directory, [string] $Prefix) {
    foreach ($file in Get-ChildItem -LiteralPath $Directory -Recurse -File) {
        $relative = $file.FullName.Substring($Directory.Length + 1).Replace('\', '/')
        $files["$Prefix/$relative"] = $file.FullName
    }
}

Add-InstallerTree (Join-Path $root "build\installer-runtime\$Arch") 'runtime'
Add-InstallerTree (Join-Path $PSScriptRoot 'licenses') 'packaging/licenses'
foreach ($name in @('install.bat', 'installer.ps1', 'migrate_resource_packs.ps1', 'INSTALLER_REFERENCE.md')) {
    $files[$name] = Join-Path $PSScriptRoot $name
}
foreach ($name in @('project-state.json', 'LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md')) {
    $files[$name] = Join-Path $root $name
}
# 保持文档相对路径和语言切换链接，离线也能查阅安装与游戏指南。
foreach ($name in @(
    'README.md', 'README.zh-CN.md', 'CONTRIBUTING.md', 'CONTRIBUTING.zh-CN.md',
    'rtxremix-java/README.md', 'rtxremix-java/README.zh-CN.md',
    'tools/README.md', 'tools/README.zh-CN.md'
)) {
    $files[$name] = Join-Path $root $name
}
foreach ($name in @('INSTALL.md', 'INSTALLER_REFERENCE.md')) {
    $files["packaging/$name"] = Join-Path $PSScriptRoot $name
}
foreach ($folder in @('docs', 'tools/docs')) {
    foreach ($guide in Get-ChildItem -LiteralPath (Join-Path $root $folder) -File -Filter '*.md') {
        $files["$folder/$($guide.Name)"] = $guide.FullName
    }
}
if ($Arch -eq 'win64' -and $env:LLVM_MINGW_HOME) {
    $files['LLVM-LICENSE.txt'] = Join-Path $env:LLVM_MINGW_HOME 'LICENSE.TXT'
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$dist = [IO.Directory]::CreateDirectory((Join-Path $root 'build\distributions'))
$dest = Join-Path $dist.FullName "$($manifest.mod.id)-$($manifest.mod.version)-$Arch-zh-CN.zip"
$temp = "$dest.$([guid]::NewGuid().ToString('N')).tmp"
try {
    $zip = [IO.Compression.ZipFile]::Open($temp, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in $files.GetEnumerator()) {
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $zip, $file.Value, $file.Key, [IO.Compression.CompressionLevel]::Fastest)
        }
    } finally {
        $zip.Dispose()
    }
    if ((Get-FileHash -LiteralPath $files['project-state.json']).Hash -ne $manifestHash) {
        throw '构建期间版本清单发生变化，请重新打包。'
    }
    if ([IO.File]::Exists($dest)) {
        [IO.File]::Replace($temp, $dest, [System.Management.Automation.Language.NullString]::Value)
    } else {
        [IO.File]::Move($temp, $dest)
    }
    Write-Host "安装包已生成 $dest"
} finally {
    if ([IO.File]::Exists($temp)) { [IO.File]::Delete($temp) }
}
