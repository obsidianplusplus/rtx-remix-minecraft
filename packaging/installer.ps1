# SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
# SPDX-License-Identifier: Apache-2.0

<#
.SYNOPSIS
    RTX Remix for Minecraft 安装向导，适用于 Windows PowerShell 5.1。
.DESCRIPTION
    双击 install.bat 选择安装、升级、修复、卸载或导出。自动部署使用 -Unattended。
    运行前请退出游戏和启动器。输出目录、游戏目录和 Java 路径可以包含空格及汉字。
.PARAMETER Mode
    Install 安装或更换加载器，Upgrade 升级，Repair 重装当前版本，Uninstall 卸载，Export 导出。
.PARAMETER Launcher
    Microsoft 代表 Minecraft 官方启动器，Prism 代表 Prism Launcher。Both 仅用于卸载。
.PARAMETER ProfileStore
    官方启动器的配置文件。Classic 对应 launcher_profiles.json，Store 对应 Microsoft Store。
.PARAMETER ProfileId
    官方启动器 profiles 下的配置键。存在多个匹配配置时，无人值守安装必须明确指定。
.PARAMETER JavaPath
    指定与主机架构一致的 Java 安装目录、java.exe 或 javaw.exe。留空时自动检测。
.PARAMETER MinecraftVersion
    发行包所含的游戏版本。
.PARAMETER ModLoader
    发行包所含的模组加载器。
.PARAMETER Unattended
    不显示交互菜单。请同时指定操作、游戏版本和加载器。
.PARAMETER AcknowledgeDataLoss
    无人值守卸载时确认删除。
.PARAMETER OutputPath
    导出的 Prism 实例压缩包路径，扩展名为 .zip。
.PARAMETER PrismVersion
    要下载的 Prism 便携版版本号。默认使用最新版本。
.PARAMETER PrismDataDir
    已有 Prism 的数据目录。
.PARAMETER SkipHashCheck
    跳过下载校验，存在安全风险，仅供排查问题。
.PARAMETER GitHubToken
    访问 GitHub API 的令牌，也可通过 GITHUB_TOKEN 提供。
.PARAMETER DevServer
    可选的服务器地址。留空时保留原有服务器列表。
.PARAMETER Mod
    Install 安装模组和启动环境，Skip 仅安装所选附加内容。
.PARAMETER ArtPack
    Install 安装材质包，Skip 跳过。
.PARAMETER World
    Install 安装展示世界，Skip 跳过。已有同名世界始终保留。
.EXAMPLE
    .\installer.ps1 -Mode Install -Launcher Microsoft -MinecraftVersion 1.21.1 -ModLoader Fabric
.EXAMPLE
    .\installer.ps1 -Mode Install -Unattended -Launcher Prism -MinecraftVersion 1.21.1 -ModLoader Forge
#>
[CmdletBinding()]
param(
    [ValidateSet('Install', 'Upgrade', 'Repair', 'Uninstall', 'Export')]
    [string]$Mode,

    [ValidateSet('Prism', 'Microsoft', 'Both')]
    [string]$Launcher,

    [ValidateSet('Classic', 'Store')]
    [string]$ProfileStore,

    [string]$ProfileId,

    [string]$JavaPath,

    [string]$ModLoader,

    [string]$MinecraftVersion,

    [switch]$Unattended,

    [switch]$AcknowledgeDataLoss,

    [string]$OutputPath,

    [string]$PrismVersion = 'latest',

    [string]$PrismDataDir,

    [switch]$SkipHashCheck,

    [string]$GitHubToken,

    [string]$DevServer,

    [ValidateSet('Install', 'Skip')]
    [string]$Mod,

    [ValidateSet('Install', 'Skip')]
    [string]$ArtPack,

    [ValidateSet('Install', 'Skip')]
    [string]$World
)

# 不在全局启用出错即停。探测不存在的文件、命令和目录时需要允许非终止错误，写入步骤自行捕获异常。
$ErrorActionPreference = 'Continue'

# 常量与清单管理的项目状态。
$script:APP_VERSION          = $null
$script:PRISM_INSTANCE_NAME  = 'NVIDIA RTX Remix for Minecraft'
# 旧版实例名称按从新到旧的顺序排列，仅用于识别已安装的版本。
$script:PRISM_INSTANCE_LEGACY_NAMES = @(
    'NVIDIA RTX Remix',
    'RTX Remix 1.21.1 (Fabric)'
)
$script:PRISM_PORTABLE_DIR   = Join-Path $env:LOCALAPPDATA 'RtxRemixMinecraft\PrismLauncher'
# 便携版可放在任意位置，记录用户在向导中指定的 Prism 数据目录。
$script:PRISM_DATA_DIR_RECORD = Join-Path $env:LOCALAPPDATA 'RtxRemixMinecraft\prism-data-dir.txt'
$script:MANAGED_JDK_DIR      = $null
$script:MC_VERSION           = $null
$script:KEEP_LAUNCHER_JVM    = $false
$script:JAVA_TARGET          = $null
$script:FABRIC_INSTALLER_VER = '1.0.1'
# Fabric 安装器的配置键只含游戏版本。版本目录还包含加载器版本，升级时必须匹配后者。
$script:PRISM_FALLBACK_VERSION = '9.1'

# Prism 便携版的已验证 SHA-256。在 GitHub API 限流或校验文件不可用时仍可验证已知版本。
$script:PRISM_KNOWN_HASHES = @{
    # 9.x 支持的最低版本，校验值取自下载的压缩包。
    '9.1|MSVC-Portable'           = 'b2441ce28e959627b0d5f6361c7ff8fee4ef8fa54ecb922ec734c259d4fe95ff'
    '9.1|MSVC-arm64-Portable'     = '6c9487fbcc87ebcce57dbff6bced512ee2cda8aceaccdb86a5dbd6ec32d9110f'
    '9.2|MSVC-Portable'           = '82d485650049ff0ef834d08621292b0d1439ce433d43c130fd60686f9caad82b'
    '9.2|MSVC-arm64-Portable'     = '7f89eb7899a247efcc3f58aede04cdb02fc556d65dd41e144ce9d6b1f9905418'
    '9.3|MSVC-Portable'           = 'e04fc4f349610b83be14d083f9365e4a7974be8113ac7fa1530e6fa46cca528d'
    '9.3|MSVC-arm64-Portable'     = '3dc56a83cf168f3fb8d901c2a5a4e98d3c90fe6c202f148625a7277136ff4c1b'
    '9.4|MSVC-Portable'           = '29c5cf47bc454fa6220925b4b988e4590dc7a3fa3920831d7d4fd79118773724'
    '9.4|MSVC-arm64-Portable'     = 'c37514a0ae7f0051337119d80355389061ed8c2dfa98f8ff0688b965321c6477'

    # 10.x 的摘要来自 GitHub API。
    '10.0.0|MSVC-Portable'        = 'b9606f5745bd6a85e2b077803006cc5db9f59c1833775b6e3528ee956cc09e48'
    '10.0.0|MSVC-arm64-Portable'  = '3e4e79abf1d3665bc9527b8d4112a17754c5395cec040fc8d48c76425b647558'
    '10.0.1|MSVC-Portable'        = 'f7958f7afb9a25883d128b628a9aeb1af93a53e09fe924c05f575370608f0aa1'
    '10.0.1|MSVC-arm64-Portable'  = '4e5a3cefc24ad36733acf173295298c684b0d68d4ebdd2b8b83efc251299051f'
    '10.0.2|MSVC-Portable'        = '9e30e1fe0615184766d2a14b9d27b60c1c6c482b0fcc6174cb326a5fe276f2bf'
    '10.0.2|MSVC-arm64-Portable'  = '53341fda065d0bc43daa0240e084b9be0f5988fa0d50affefd8107fcb8bf51d4'
    '10.0.5|MSVC-Portable'        = '2ef7b0da51c270ba8065dcb1900288df331ec8fd6a3521a786c10c76c70fcc06'
    '10.0.5|MSVC-arm64-Portable'  = 'd0f02a7eddc1db22aac5ebce3b43195b6670352205dcb93e64077553a359f279'

    # 11.x 的摘要来自 GitHub API。
    '11.0.0|MSVC-Portable'        = 'a00bc7efb0a57800bf7dbca181657264edc91c4eecbb23d37214d5ccbcca7a0f'
    '11.0.0|MSVC-arm64-Portable'  = '00810a6aa582e1515ec5b4693100750bd7ac536944ed15d67fc3cc4984f687ee'
    '11.0.1|MSVC-Portable'        = '16bd4b074879f5029aefa8855be7929ec59fe69e2788054795e0b0d51595c67c'
    '11.0.1|MSVC-arm64-Portable'  = 'ec85cbb95119bf58ed6406cc21caf5de1c5ec2ee7d39aa54051dbbbcc7f3b04c'
    '11.0.2|MSVC-Portable'        = '2370410de1e631aa06da58d042fb0acfc69dedaf90e97b7dfa3dee1c48a77f71'
    '11.0.2|MSVC-arm64-Portable'  = 'afa21a7de02d3635c74a4fa408f7a6765535ef200eef47b1f44e648bbef7e6e2'
}

# 校验值按安装程序的完整版本区分，不能在不同 Minecraft 版本间复用旧摘要。
$script:FABRIC_INSTALLER_SHA256 = '62edf170bdcc41edea85d33acf3eb85474258699b3d41f9418d286c836cb088d'
$script:LOADER_INSTALLER_SHA256 = @{
    'forge-1.20.1-47.4.29-installer.jar' = 'a60f4e219abc6ae5ab5c9c0458741fbb8aba15deaf444810ff61bf3e94e907f4'
    'forge-1.20.6-50.2.15-installer.jar' = '69e5be0258757de8ac84217fdcb81ec55942171a30b1c2b0dcc4eb77dd7cf40e'
    'neoforge-20.5.21-beta-installer.jar' = 'a7161d984a5f72395c53557e546e555290f1e2f4a7e4b3b701a0f9a21509b66e'
    'neoforge-20.6.144-installer.jar' = 'c3d5ba609ba9fbc6e49cd1aa0968234728c89cc726b49fe29d71e2b481a1b3d0'
    'forge-1.21-51.0.33-installer.jar' = 'e59cbc05af015b2e6c083703a60f931b88e931f14cc9c97c401d4f72fc14e1ec'
    'forge-26.4.1-68.0.0-installer.jar' = '629b346a4636465dd9943797461d402d79a8409daf0719618bc63577813f9b0e'
    'neoforge-26.4.1.0-beta-installer.jar' = '16e1155c006ab33cb0f970eab979b25c3a54144673bd8dba96d9e13ec8cfba08'
    'forge-1.21.1-52.1.20-installer.jar' = '6b83521a70aaf5371af8c4c9f97d930d51ec4266ac6ec3bc975182fba2ef9f62'
    'neoforge-21.0.167-installer.jar' = '41f27bce9874fdb51040eb76ca89830c49e0dd0be4261a9dabbab3cd7c9f1687'
    'neoforge-21.1.265-installer.jar' = 'a547ccc30a80a675d1c61d04b55d10c45c39a86971e09731482c50a24399d1a2'
}

# Prism 9.0 的 Windows MSVC 便携包存在已知故障，新安装必须满足以下最低版本。
$script:PRISM_MIN_PORTABLE_VERSION = '9.1'

# 始终与 Fabric 的 loom.runs.client.vmArgs 保持一致。官方启动器与 Prism 的内存参数分别处理。
$script:RECOMMENDED_JVM_ARGS = '-Xmx2G -XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:G1NewSizePercent=20 -XX:G1ReservePercent=20 -XX:MaxGCPauseMillis=50 -XX:G1HeapRegionSize=32M -XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump'

# 旧版推荐参数按发布日期排列，保留原始写法，用于识别可以自动更新的配置。修改推荐参数时把旧值追加到这里。
$script:PREVIOUS_RECOMMENDED_JVM_ARGS = @(
    '-XX:MaxRAMPercentage=100.0 -XX:+UseZGC -XX:+ZGenerational -Xss1M -XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump'
    '-XX:MaxRAMPercentage=100.0 -XX:SoftMaxHeapSize=8G -XX:+UseZGC -XX:+ZGenerational -XX:ZUncommitDelay=30 -Xss1M -XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump'
    '-Xmx12G -XX:SoftMaxHeapSize=8G -XX:+UseZGC -XX:+ZGenerational -XX:ZUncommitDelay=30 -Xss1M -XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump'
)

# 没有指定初始堆大小时，Prism 实例沿用此默认值。
$script:PRISM_MIN_MEM_MIB = 512

# 最大堆和初始堆各有两种等价的 JVM 参数写法。
$script:MAX_HEAP_OPTIONS = @('-Xmx', '-XX:MaxHeapSize=')
$script:MIN_HEAP_OPTIONS = @('-Xms', '-XX:InitialHeapSize=')

# Prism 会区分大小写检查实例参数。命中这些规则会阻止启动。
$script:PRISM_REFUSED_JVM_ARG = '-XX:PermSize=|-Xm[sx]|-XX-MaxHeapSize|-XX:InitialHeapSize|-version:'

# 在 instance.cfg 旁用 JSON 记录上次写入的启动参数和内存设置，升级时据此保护玩家的修改。
$script:PRISM_INSTALLER_RECORD = 'rtx-remix-installer.json'
$script:PRISM_INSTALLER_RECORD_KEYS = @('JvmArgs', 'OverrideMemory', 'MinMemAlloc', 'MaxMemAlloc')

# 安装组件与脚本位于同一发行目录。
$script:SCRIPT_DIR = Split-Path -Parent $MyInvocation.MyCommand.Path

# 通用逻辑读取清单，加载器适配器只实现无法用数据表示的安装行为。
$script:LOADER_PROVIDERS = [ordered]@{
    fabric = [ordered]@{
        MicrosoftKind         = 'Fabric'
        MicrosoftProfileName  = 'NVIDIA RTX Remix for Minecraft'
        InstallerMinimumJava  = 8
        VersionIdKind         = 'Fabric'
    }
    forge = [ordered]@{
        MicrosoftKind         = 'Installer'
        MicrosoftProfileName  = 'NVIDIA RTX Remix for Minecraft (Forge)'
        InstallerMinimumJava  = 21
        VersionIdKind         = 'Forge'
        InstallerRepository   = 'https://maven.minecraftforge.net'
        InstallerGroupPath    = 'net/minecraftforge/forge'
        InstallerArtifact     = 'forge'
        InstallerClientArg    = '--installClient'
        InstallerReleaseIncludesMinecraft = $true
    }
    neoforge = [ordered]@{
        MicrosoftKind         = 'Installer'
        MicrosoftProfileName  = 'NVIDIA RTX Remix for Minecraft (NeoForge)'
        InstallerMinimumJava  = 21
        VersionIdKind         = 'NeoForge'
        InstallerRepository   = 'https://maven.neoforged.net/releases'
        InstallerGroupPath    = 'net/neoforged/neoforge'
        InstallerArtifact     = 'neoforge'
        InstallerClientArg    = '--install-client'
        InstallerReleaseIncludesMinecraft = $false
    }
}
$script:LOADER_CATALOG = $null
$script:DEFAULT_LOADER_ID = $null
$script:PROJECT_STATE_PATH = $null
$script:PROJECT_CATALOG = $null
$script:DEFAULT_MINECRAFT_VERSION = $null
$script:AVAILABLE_MINECRAFT_VERSIONS = @()

function Get-ProjectStatePath {
    # 发行包的清单和脚本同级，源码的清单位于 packaging 的上一级。
    $candidates = @()
    if ($env:RTXREMIX_PROJECT_STATE) {
        $candidates += $env:RTXREMIX_PROJECT_STATE
    }
    $candidates += @(
        (Join-Path $script:SCRIPT_DIR 'project-state.json'),
        (Join-Path (Split-Path -Parent $script:SCRIPT_DIR) 'project-state.json')
    )
    foreach ($candidate in $candidates | Select-Object -Unique) {
        if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
    }
    throw "Missing project-state.json. A release bundle must stage it beside installer.ps1."
}

function Get-PackagedVersionRoot {
    param(
        [Parameter(Mandatory)] [string]$VersionId,
        [Parameter(Mandatory)] [pscustomobject]$VersionState,
        [int]$DeclaredVersionCount
    )
    $versionedRoot = Join-Path $script:SCRIPT_DIR "components\$VersionId"
    if (Test-Path -LiteralPath $versionedRoot -PathType Container) {
        $hasLoaderSubtree = @($VersionState.loaders.PSObject.Properties | Where-Object {
            Test-Path -LiteralPath (Join-Path $versionedRoot $_.Name) -PathType Container
        }).Count -gt 0
        if ($hasLoaderSubtree) { return "components\$VersionId" }
    }
    # 单版本包按加载器分目录，多版本包先按游戏版本、再按加载器分目录。
    $directRoot = Join-Path $script:SCRIPT_DIR 'components'
    $directLoaderDirectories = @($VersionState.loaders.PSObject.Properties | ForEach-Object {
        $path = Join-Path $directRoot $_.Name
        if (Test-Path -LiteralPath $path -PathType Container) { $path }
    })
    if ($DeclaredVersionCount -eq 1 -and $directLoaderDirectories.Count -gt 0) {
        return 'components'
    }
    # 单版本发行包也携带完整清单。根据实际组件的文件名识别选中的版本。
    $versionPattern = "*-mc$VersionId-*.jar"
    $hasVersionedJar = @($directLoaderDirectories | Where-Object {
        @(Get-ChildItem -LiteralPath $_ -File -Filter $versionPattern -ErrorAction SilentlyContinue).Count -gt 0
    }).Count -gt 0
    if ($hasVersionedJar) {
        return 'components'
    }
    return $null
}

function New-LoaderCatalog {
    param(
        [Parameter(Mandatory)] [string]$VersionId,
        [Parameter(Mandatory)] [pscustomobject]$VersionState,
        [Parameter(Mandatory)] [string]$ArtifactRoot
    )
    $minecraft = $VersionState.minecraft
    if ($minecraft -isnot [pscustomobject] -or
        [string]::IsNullOrWhiteSpace([string]$minecraft.version) -or
        [string]$minecraft.version -cne $VersionId -or
        $minecraft.javaTarget -isnot [int] -or
        $minecraft.javaTarget -lt 8 -or
        $minecraft.dataVersion -isnot [int] -or
        $minecraft.dataVersion -le 0) {
        throw "project-state.json versions.$VersionId must declare matching minecraft.version, javaTarget, and dataVersion."
    }
    if ($minecraft.PSObject.Properties['javaRuntime'] -and
        ($minecraft.javaRuntime -isnot [int] -or $minecraft.javaRuntime -lt $minecraft.javaTarget)) {
        throw "Minecraft $VersionId 的 javaRuntime 必须是大于或等于 javaTarget 的整数。"
    }
    if (-not $VersionState.PSObject.Properties['loaders'] -or
        $VersionState.loaders -isnot [pscustomobject] -or
        $VersionState.loaders.PSObject.Properties.Count -eq 0) {
        throw "project-state.json field 'versions.$VersionId.loaders' must be a non-empty object."
    }
    $defaultLoaderId = ([string]$VersionState.defaultLoader).Trim().ToLowerInvariant()
    if (-not $defaultLoaderId) {
        throw "project-state.json field 'versions.$VersionId.defaultLoader' must be a non-empty string."
    }

    $catalog = [ordered]@{}
    $usedProviders = @{}
    $installedJars = @{}
    foreach ($property in $VersionState.loaders.PSObject.Properties) {
        $id = [string]$property.Name
        $declaration = $property.Value
        $loaderPath = "versions.$VersionId.loaders.$id"
        if (-not $id -or $id -cne $id.ToLowerInvariant() -or $id -notmatch '^[a-z][a-z0-9-]*$') {
            throw "project-state.json loader key '$id' for Minecraft $VersionId must be a lowercase slug."
        }
        if ($declaration -isnot [pscustomobject]) {
            throw "project-state.json field '$loaderPath' must be an object."
        }
        $providerId = ([string]$declaration.provider).Trim().ToLowerInvariant()
        if (-not $providerId -or -not $script:LOADER_PROVIDERS.Contains($providerId)) {
            throw "project-state.json loader '$id' for Minecraft $VersionId names unsupported provider '$($declaration.provider)'."
        }
        if ($usedProviders.ContainsKey($providerId)) {
            throw "project-state.json loaders '$($usedProviders[$providerId])' and '$id' for Minecraft $VersionId both name provider '$providerId'; installer providers are one-to-one."
        }
        $usedProviders[$providerId] = $id
        $provider = $script:LOADER_PROVIDERS[$providerId]
        if ([int]$provider.InstallerMinimumJava -gt [int]$minecraft.javaTarget) {
            throw "Loader provider '$providerId' needs Java $($provider.InstallerMinimumJava), above Minecraft $VersionId's Java target $($minecraft.javaTarget)."
        }
        foreach ($field in @('displayName', 'module', 'installedJar', 'builtinResourcePack')) {
            if ([string]::IsNullOrWhiteSpace([string]$declaration.$field)) {
                throw "project-state.json field '$loaderPath.$field' must be a non-empty string."
            }
        }
        $expectedModule = "versions/$VersionId/$id"
        if ([string]$declaration.module -cne $expectedModule) {
            throw "project-state.json field '$loaderPath.module' must be '$expectedModule'."
        }
        $installedJar = [string]$declaration.installedJar
        if ($installedJar -ne [IO.Path]::GetFileName($installedJar) -or $installedJar -notmatch '\.jar$') {
            throw "project-state.json field '$loaderPath.installedJar' must be a JAR file name without a path."
        }
        if ($installedJars.ContainsKey($installedJar.ToLowerInvariant())) {
            throw "project-state.json loaders '$($installedJars[$installedJar.ToLowerInvariant()])' and '$id' for Minecraft $VersionId declare the same installedJar '$installedJar'."
        }
        $installedJars[$installedJar.ToLowerInvariant()] = $id
        foreach ($objectField in @('developmentArtifact', 'packagedArtifact', 'gradle', 'prism', 'loader')) {
            if (-not $declaration.PSObject.Properties[$objectField] -or
                $declaration.$objectField -isnot [pscustomobject]) {
                throw "project-state.json field '$loaderPath.$objectField' must be an object."
            }
        }
        foreach ($field in @('directory', 'pattern')) {
            if ([string]::IsNullOrWhiteSpace([string]$declaration.developmentArtifact.$field)) {
                throw "project-state.json field '$loaderPath.developmentArtifact.$field' must be a non-empty string."
            }
            if ([string]::IsNullOrWhiteSpace([string]$declaration.packagedArtifact.$field)) {
                throw "project-state.json field '$loaderPath.packagedArtifact.$field' must be a non-empty string."
            }
        }
        foreach ($field in @('build', 'test', 'package')) {
            if ([string]::IsNullOrWhiteSpace([string]$declaration.gradle.$field)) {
                throw "project-state.json field '$loaderPath.gradle.$field' must be a non-empty string."
            }
        }
        if ($declaration.gradle.PSObject.Properties['prepare'] -and
            $null -ne $declaration.gradle.prepare -and
            $declaration.gradle.prepare -isnot [array]) {
            throw "project-state.json field '$loaderPath.gradle.prepare' must be an array of strings."
        }
        foreach ($field in @('uid', 'name', 'version')) {
            if ([string]::IsNullOrWhiteSpace([string]$declaration.prism.$field)) {
                throw "project-state.json field '$loaderPath.prism.$field' must be a non-empty string."
            }
        }
        $loaderVersion = [string]$declaration.loader.version
        if ([string]::IsNullOrWhiteSpace($loaderVersion)) {
            throw "project-state.json field '$loaderPath.loader.version' must be a non-empty string."
        }
        if ([string]$declaration.prism.version -ne $loaderVersion) {
            throw "project-state.json loader '$id' for Minecraft $VersionId has prism.version that disagrees with loader.version."
        }
        $entry = [ordered]@{}
        foreach ($key in $provider.Keys) { $entry[$key] = $provider[$key] }
        $entry.Id = $id
        $entry.Provider = $providerId
        $entry.DisplayName = [string]$declaration.displayName
        $entry.Module = [string]$declaration.module
        $entry.DevelopmentArtifactDirectory = [string]$declaration.developmentArtifact.directory
        $entry.DevelopmentArtifactPattern = [string]$declaration.developmentArtifact.pattern
        $entry.PackagedArtifactPattern = [string]$declaration.packagedArtifact.pattern
        $entry.InstalledJar = $installedJar
        $entry.BuiltInResourcePack = [string]$declaration.builtinResourcePack
        $entry.PrismUid = [string]$declaration.prism.uid
        $entry.PrismCachedName = [string]$declaration.prism.name
        $entry.LoaderVersion = $loaderVersion
        $entry.ArtifactDirectory = Join-Path $ArtifactRoot $id
        $entry.VersionId = switch ($provider.VersionIdKind) {
            'Fabric' { "fabric-loader-$loaderVersion-$VersionId" }
            'Forge' { "$VersionId-forge-$loaderVersion" }
            'NeoForge' { "neoforge-$loaderVersion" }
            default { throw "Loader provider '$providerId' has unknown version ID kind '$($provider.VersionIdKind)'." }
        }
        $entry.MicrosoftProfileKey = if ($provider.MicrosoftKind -eq 'Fabric') {
            "fabric-loader-$VersionId"
        } else {
            "rtx-remix-$id-$VersionId"
        }
        $catalog[$id] = [pscustomobject]$entry
    }
    if (-not $catalog.Contains($defaultLoaderId)) {
        throw "project-state.json versions.$VersionId.defaultLoader '$defaultLoaderId' is not present in loaders."
    }
    return [pscustomobject]@{
        Id = $VersionId
        State = $VersionState
        Loaders = $catalog
        DefaultLoaderId = $defaultLoaderId
        ArtifactRoot = $ArtifactRoot
    }
}

function Set-MinecraftVersion {
    param([Parameter(Mandatory)] [string]$VersionId)
    if (-not $script:PROJECT_CATALOG.Contains($VersionId)) {
        throw "Unknown Minecraft version '$VersionId'. Supported versions: $($script:AVAILABLE_MINECRAFT_VERSIONS -join '|')."
    }
    if ($script:AVAILABLE_MINECRAFT_VERSIONS -cnotcontains $VersionId) {
        throw "Minecraft $VersionId is declared but this release has no staged components subtree for it."
    }
    $selected = $script:PROJECT_CATALOG[$VersionId]
    $minecraft = $selected.State.minecraft
    $script:MC_VERSION = $VersionId
    $script:KEEP_LAUNCHER_JVM = $minecraft.launcherJvmDefaults -eq $true
    $script:JAVA_TARGET = if ($minecraft.javaRuntime) { [int]$minecraft.javaRuntime } else { [int]$minecraft.javaTarget }
    $script:MC_DATA_VERSION = [int]$minecraft.dataVersion
    $script:MANAGED_JDK_DIR = Join-Path $env:LOCALAPPDATA "RtxRemixMinecraft\jdk-$($script:JAVA_TARGET)"
    $script:DEFAULT_LOADER_ID = $selected.DefaultLoaderId
    $script:LOADER_CATALOG = $selected.Loaders
}

function Select-MinecraftVersion {
    param([string]$Preferred, [switch]$Unattended)
    if ($Preferred) {
        Set-MinecraftVersion -VersionId $Preferred
        return $Preferred
    }
    if ($script:MC_VERSION) { return $script:MC_VERSION }
    if ($Unattended) {
        throw "-MinecraftVersion is required in -Unattended mode. Supported versions: $($script:AVAILABLE_MINECRAFT_VERSIONS -join '|')."
    }
    $items = @(foreach ($versionId in $script:AVAILABLE_MINECRAFT_VERSIONS) {
        $version = $script:PROJECT_CATALOG[$versionId]
        [pscustomobject]@{
            Label = "Minecraft $versionId"
            Hint = ($version.Loaders.Values.DisplayName -join ' / ')
            Value = $versionId
        }
    })
    $selected = Invoke-Menu -Title '  请选择 Minecraft 版本' `
        -Items $items -Selected $script:DEFAULT_MINECRAFT_VERSION
    if (-not $selected) { throw 'Cancelled by user.' }
    Set-MinecraftVersion -VersionId $selected
    return $selected
}

function Initialize-LoaderCatalog {
    param([string]$PreferredMinecraftVersion)
    $manifestPath = Get-ProjectStatePath
    try {
        $manifest = [IO.File]::ReadAllText($manifestPath, [Text.UTF8Encoding]::new($false)) |
            ConvertFrom-Json -ErrorAction Stop
    } catch {
        throw "Cannot read loader manifest ${manifestPath}: $($_.Exception.Message)"
    }
    if ([string]$manifest.schema -cne 'multi-version/v1') {
        throw "project-state.json schema must be 'multi-version/v1', got '$($manifest.schema)'."
    }
    if ($manifest.mod -isnot [pscustomobject] -or
        [string]::IsNullOrWhiteSpace([string]$manifest.mod.id) -or
        [string]::IsNullOrWhiteSpace([string]$manifest.mod.version)) {
        throw "project-state.json fields 'mod.id' and 'mod.version' must be non-empty strings."
    }
    $script:MOD_ID = [string]$manifest.mod.id
    $script:APP_VERSION = [string]$manifest.mod.version
    $architectures = @($manifest.architectures)
    if ($architectures.Count -eq 0 -or
        @($architectures | Select-Object -Unique).Count -ne $architectures.Count -or
        @($architectures | Where-Object { $_ -notin @('win64', 'arm64') }).Count -ne 0) {
        throw "project-state.json architectures must contain unique win64/arm64 values."
    }
    $script:ARCHITECTURES = $architectures
    if (-not $manifest.PSObject.Properties['versions'] -or
        $manifest.versions -isnot [pscustomobject] -or
        $manifest.versions.PSObject.Properties.Count -eq 0) {
        throw "project-state.json field 'versions' must be a non-empty object."
    }
    $defaultVersion = ([string]$manifest.defaultMinecraftVersion).Trim()
    if (-not $defaultVersion -or -not $manifest.versions.PSObject.Properties[$defaultVersion]) {
        throw "project-state.json defaultMinecraftVersion must name a declared version."
    }

    $catalog = [ordered]@{}
    $available = @()
    $versionProperties = @($manifest.versions.PSObject.Properties)
    $isReleaseBundle = (Split-Path -Parent $manifestPath) -eq $script:SCRIPT_DIR
    foreach ($property in $versionProperties) {
        $versionId = [string]$property.Name
        if ($versionId -notmatch '^\d+\.\d+(?:\.\d+)?(?:[-+][0-9A-Za-z.-]+)?$' -or
            $property.Value -isnot [pscustomobject]) {
            throw "Every project-state.json version key must be a Minecraft version string with an object value."
        }
        $artifactRoot = Get-PackagedVersionRoot -VersionId $versionId `
            -VersionState $property.Value -DeclaredVersionCount $versionProperties.Count
        if (-not $isReleaseBundle) {
            $artifactRoot = if ($versionProperties.Count -eq 1) { 'components' } else { "components\$versionId" }
        } elseif ($artifactRoot) {
            $available += $versionId
        }
        $catalogArtifactRoot = if ($artifactRoot) { $artifactRoot } else { "components\$versionId" }
        $catalog[$versionId] = New-LoaderCatalog -VersionId $versionId `
            -VersionState $property.Value -ArtifactRoot $catalogArtifactRoot
    }
    if (-not $isReleaseBundle) {
        $available = @($versionProperties | ForEach-Object { $_.Name })
    }
    if ($available.Count -eq 0) {
        throw "This release has no staged components subtree for any declared Minecraft version."
    }
    $script:PROJECT_STATE_PATH = $manifestPath
    $script:PROJECT_CATALOG = $catalog
    $script:DEFAULT_MINECRAFT_VERSION = $defaultVersion
    $script:AVAILABLE_MINECRAFT_VERSIONS = @($available)
    # 源码检出的工具与独立测试可直接使用默认目标，发行包仍按实际携带的版本选择。
    $script:MC_VERSION = $null
    if ($PreferredMinecraftVersion) {
        Set-MinecraftVersion -VersionId $PreferredMinecraftVersion
    } elseif (-not $isReleaseBundle) {
        Set-MinecraftVersion -VersionId $defaultVersion
    } elseif ($available.Count -eq 1) {
        Set-MinecraftVersion -VersionId $available[0]
    }
}

function Get-LoaderCatalog { return $script:LOADER_CATALOG }
function Get-LoaderProvider {
    param([Parameter(Mandatory)] [string]$ModLoader)
    $id = $ModLoader.ToLowerInvariant()
    if (-not $script:LOADER_CATALOG.Contains($id)) {
        throw "Unknown mod loader '$ModLoader'. Supported loaders: $(($script:LOADER_CATALOG.Values.DisplayName) -join ', ')."
    }
    return $script:LOADER_CATALOG[$id]
}
function Test-LoaderName {
    param([string]$ModLoader)
    return [bool]($ModLoader -and $script:LOADER_CATALOG.Contains($ModLoader.ToLowerInvariant()))
}
function Get-LoaderDisplayNames { return @($script:LOADER_CATALOG.Values | ForEach-Object DisplayName) }
function Get-ModArtifactLoader {
    param([string]$FileName)
    if (-not $FileName -or $FileName -match '-(sources|dev|javadoc)\.jar$') { return $null }
    foreach ($loader in $script:LOADER_CATALOG.Values) {
        if ($FileName -eq $loader.InstalledJar) { return $loader.DisplayName }
    }
    foreach ($loader in $script:LOADER_CATALOG.Values) {
        $published = [regex]::Escape($loader.PackagedArtifactPattern)
        $published = $published.Replace([regex]::Escape('{modVersion}'), '.+')
        $published = $published.Replace([regex]::Escape('{minecraftVersion}'), '.+')
        $dualArchitecture = $published.Replace([regex]::Escape('-{architecture}'), '')
        if ($FileName -match "^${dualArchitecture}$") { return $loader.DisplayName }
        $architecturePattern = '(?:' +
            (($script:ARCHITECTURES | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')'
        $published = $published.Replace([regex]::Escape('{architecture}'), $architecturePattern)
        $published = "^${published}$"
        if ($FileName -match $published) { return $loader.DisplayName }
    }
    # 升级和卸载时兼容旧命名，优先识别含加载器名称的文件。
    foreach ($loader in $script:LOADER_CATALOG.Values | Where-Object Provider -ne 'fabric') {
        $qualified = '^rtx-remix-renderer-' + [regex]::Escape($loader.Id) + '-.+\.jar$'
        if ($FileName -match $qualified) { return $loader.DisplayName }
    }
    if ($FileName -match '^rtx-remix-renderer-.+\.jar$') {
        $fabric = @($script:LOADER_CATALOG.Values | Where-Object Provider -eq 'fabric')
        if ($fabric.Count -eq 1) { return $fabric[0].DisplayName }
    }
    return $null
}

# 单独载入函数进行测试时，也要初始化版本目录。
Initialize-LoaderCatalog -PreferredMinecraftVersion $MinecraftVersion
# 有多个组件时，尚未选定加载器的状态页显示通用名称。
$script:AMBIGUOUS_MOD_PACKAGE = '(more than one mod JAR)'

# 基础材质现已内置于模组，旧资源包只用于迁移识别。
$script:LEGACY_RESOURCE_PACK_PATH = 'resourcepacks\RtxRemix-LabPBR'

# 可选高清材质包位于 resourcepacks 目录，文件名带版本号。
$script:ART_PACK_PATTERN = '^RTX-Remix-Materials-\d+\.\d+\.\d+\.zip$'
# 新建 options.txt 时写入目标游戏的数据版本，防止游戏误判为旧版设置。
$script:WORLD_ZIP_PATTERN = '^RTX-Remix-Showcase-World-v?\d+\.\d+\.\d+\.zip$'
$script:WORLD_FOLDER_NAME = 'NVIDIA RTX Demo'

# 每次运行独立创建临时目录，避免并行下载互相覆盖。
$script:SessionTempDir = $null

# 使用 Unicode 显示中文和终端边框，避免受 Windows 默认代码页影响。
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)

# 支持虚拟终端时使用 ANSI 颜色，旧终端回退到纯文本。
$ESC = [char]27
$script:C_RESET   = "$ESC[0m"
$script:C_BOLD    = "$ESC[1m"
$script:C_DIM     = "$ESC[2m"
$script:C_RED     = "$ESC[31m"
$script:C_GREEN   = "$ESC[32m"
$script:C_YELLOW  = "$ESC[33m"
$script:C_GRAY    = "$ESC[90m"
$script:C_NVGREEN = "$ESC[38;2;118;185;0m"
$script:C_LIGHTGREEN  = "$ESC[38;2;200;255;200m"   # 已选菜单项
$script:C_LIGHTYELLOW = "$ESC[38;2;255;250;200m"   # 未选菜单项

$script:ICON_OK   = "$($script:C_GREEN)$([char]0x2713)$($script:C_RESET)"
$script:ICON_ERR  = "$($script:C_RED)$([char]0x2717)$($script:C_RESET)"
$script:ICON_WARN = "$($script:C_YELLOW)$([char]0x26A0)$($script:C_RESET)"
$script:ICON_INFO = "$($script:C_NVGREEN)$([char]0x25B8)$($script:C_RESET)"

# 环境变量与 install.bat 的详细输出选项对应，只有明确指定 1 才开启。
if ($env:VERBOSE -eq '1' -and -not $PSBoundParameters.ContainsKey('Verbose')) {
    $VerbosePreference = 'Continue'
}

# 日志输出。
function Write-Info    { param([string]$Msg) Write-Host "  $($script:ICON_OK) $Msg" }
function Write-Warn    { param([string]$Msg) Write-Host "  $($script:ICON_WARN) $($script:C_YELLOW)$Msg$($script:C_RESET)" }
function Write-Err     { param([string]$Msg) [Console]::Error.WriteLine("  $($script:ICON_ERR) $($script:C_RED)$Msg$($script:C_RESET)") }
function Write-Trace   { param([string]$Msg) Write-Verbose $Msg }

$script:StepTotal   = 0
$script:StepCurrent = 0
function Start-StepCounter { param([int]$Total) $script:StepTotal = $Total; $script:StepCurrent = 0 }
function Write-Step {
    param([string]$Msg)
    $script:StepCurrent++
    Write-Host ''
    Write-Host "$($script:C_NVGREEN)[$($script:StepCurrent)/$($script:StepTotal)]$($script:C_RESET) $($script:ICON_INFO) $($script:C_BOLD)$Msg$($script:C_RESET)"
}

function Get-DisplayWidth {
    param([string]$Text)
    # 终端中的常用汉字与全角标点占两列，颜色转义序列不占列。
    $plain = $Text -replace "$ESC\[[0-9;?]*[A-Za-z]", ''
    return $plain.Length + [regex]::Matches($plain, '[\u3000-\u303f\u3400-\u9fff\uff01-\uff60]').Count
}

function Write-Banner {
    param([string]$Title, [string]$Subtitle)
    $inner = 66
    $titleWidth = Get-DisplayWidth $Title
    $padTitle = [math]::Max(0, [math]::Floor(($inner - $titleWidth) / 2))
    $padTitleR = $inner - $titleWidth - $padTitle
    $titleLine = (' ' * $padTitle) + $Title + (' ' * $padTitleR)
    $sublineContent = if ($Subtitle) { $Subtitle } else { '' }
    $subWidth = Get-DisplayWidth $sublineContent
    $padSub = [math]::Max(0, [math]::Floor(($inner - $subWidth) / 2))
    $padSubR = $inner - $subWidth - $padSub
    $subLine = (' ' * $padSub) + "$($script:C_DIM)$sublineContent$($script:C_RESET)" + (' ' * $padSubR)

    $top    = "$($script:C_NVGREEN)$([char]0x2554)$([string][char]0x2550 * $inner)$([char]0x2557)$($script:C_RESET)"
    $bot    = "$($script:C_NVGREEN)$([char]0x255A)$([string][char]0x2550 * $inner)$([char]0x255D)$($script:C_RESET)"
    $bar    = "$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)$(' ' * $inner)$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)"
    Write-Host ''
    Write-Host $top
    Write-Host $bar
    Write-Host "$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)$($script:C_BOLD)$titleLine$($script:C_RESET)$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)"
    if ($Subtitle) {
        Write-Host "$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)$subLine$($script:C_NVGREEN)$([char]0x2551)$($script:C_RESET)"
    }
    Write-Host $bar
    Write-Host $bot
    Write-Host ''
}

# 会话与临时目录管理。
function Initialize-Session {
    # 下载和暂存统一放入本次运行在 %TEMP% 下的独立子目录。
    try {
        Get-ChildItem -LiteralPath $env:TEMP -Directory -Filter 'rtx-remix-installer-*' -ErrorAction SilentlyContinue |
            Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-1) } |
            ForEach-Object {
                Write-Trace "Sweeping stale temp dir: $($_.FullName)"
                Remove-Item -LiteralPath $_.FullName -Recurse -Force -ErrorAction SilentlyContinue
            }
    } catch { Write-Trace "Stale-temp sweep failed (non-fatal): $($_.Exception.Message)" }

    $unique = [guid]::NewGuid().ToString('N').Substring(0, 8)
    $script:SessionTempDir = Join-Path $env:TEMP "rtx-remix-installer-$unique"
    New-Item -ItemType Directory -Path $script:SessionTempDir -Force | Out-Null
    Write-Trace "Session temp dir: $($script:SessionTempDir)"
}

function Remove-Session {
    if ($script:SessionTempDir -and (Test-Path -LiteralPath $script:SessionTempDir)) {
        Remove-Item -LiteralPath $script:SessionTempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}

function New-SessionTempPath {
    param([string]$Leaf)
    return Join-Path $script:SessionTempDir $Leaf
}

# 安装条件检查。
function Test-Elevated {
    # 检查当前进程是否拥有管理员权限，包括继承自父进程的提升权限。
    $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Get-DesktopUserSid {
    # 通过本会话的资源管理器进程确定交互用户的 SID。
    $sessionId = (Get-Process -Id $PID).SessionId
    try {
        $shell = Get-CimInstance -ClassName Win32_Process -Filter "Name = 'explorer.exe' AND SessionId = $sessionId" -ErrorAction Stop |
            Select-Object -First 1
        if ($shell) {
            $owner = Invoke-CimMethod -InputObject $shell -MethodName GetOwnerSid -ErrorAction Stop
            if ($owner.ReturnValue -eq 0) { return $owner.Sid }
        }
    } catch {
        Write-Trace "Could not tell who owns this session's Explorer: $($_.Exception.Message)"
    }
    return $null
}

function Test-ElevationAllowed {
    <#
      管理员权限本身不会改变安装路径。若提权后运行脚本的账户与桌面账户不同，用户目录会指向错误位置，必须在写入前检查。
    #>
    if (-not (Test-Elevated)) { return $true }
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $desktopSid = Get-DesktopUserSid
    if ($desktopSid -eq $identity.User.Value) {
        Write-Trace "Running with administrator rights as $($identity.Name), the account signed in to this desktop."
        return $true
    }
    if ($desktopSid) {
        $desktopName = try { ([Security.Principal.SecurityIdentifier]$desktopSid).Translate([Security.Principal.NTAccount]).Value } catch { $null }
        $signedIn = if ($desktopName) { "$desktopName, the account signed in to this desktop" } else { 'the account signed in to this desktop' }
        Write-Err "The installer is running as $($identity.Name), not as $signedIn."
        Write-Err "It would install into that account's folders. Close this window and start install.bat by double-clicking it."
    } else {
        Write-Err 'The installer is running as administrator and cannot tell which account is signed in to this desktop.'
        Write-Err 'Close this window and start install.bat by double-clicking it. If Windows starts every program as administrator, run this in Command Prompt instead:'
        Write-Err "  runas /trustlevel:0x20000 `"$(Join-Path $script:SCRIPT_DIR 'install.bat')`""
    }
    return $false
}

function Test-InteractiveHost {
    # 在持续集成或标准输入被重定向时禁用交互界面，避免等待按键。
    try { return (-not [Console]::IsInputRedirected) }
    catch { return $true }
}

function Test-PathLengthBudget {
    <#
      预估 Windows 旧版文件接口的 260 字符路径上限。检查使用典型的最长文件名，不能保证所有第三方文件都满足限制。
    #>
    param([string]$PrismDataDir)
    if (-not $PrismDataDir) { return }
    # 按实际会生成的路径估算可用长度。
    $probe = Join-Path (Get-PrismInstanceDir -DataDir $PrismDataDir) ".minecraft\mods\rtx-remix-renderer-$($script:APP_VERSION)-000000000000-0000000.jar"
    if ($probe.Length -gt 248) {
        Write-Warn "Prism data dir path is long ($($PrismDataDir.Length) chars). Some install paths will exceed Windows' legacy 260-char MAX_PATH limit:"
        Write-Warn "  Probe: $probe ($($probe.Length) chars)"
        Write-Warn 'Consider moving Prism to a shorter path (e.g. C:\Prism), or ensuring long-path support is enabled at the OS level (Group Policy: Computer Config -> Admin Templates -> System -> Filesystem -> Enable Win32 long paths).'
    }
}

# GitHub 身份验证。
function Get-GitHubHeaders {
    <#
      为 GitHub API 构造请求头，有可用令牌时才携带身份信息。其他主机不得接收这些请求头。
    #>
    $h = @{ 'User-Agent' = 'RtxRemixMinecraft-Installer' }
    $tok = if ($GitHubToken) { $GitHubToken } elseif ($env:GITHUB_TOKEN) { $env:GITHUB_TOKEN } else { $null }
    if ($tok) {
        $h['Authorization'] = "Bearer $tok"
        $h['X-GitHub-Api-Version'] = '2022-11-28'
    }
    return $h
}

# 下载、摘要校验与重试。
function Get-FileSha256 {
    param([string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Invoke-VerifiedDownload {
    <#
      将文件下载到指定路径并校验 SHA-256。优先使用明确指定的摘要，否则读取配套校验文件。网络故障可重试，校验失败的文件不能用于安装。
    #>
    param(
        [Parameter(Mandatory)] [string]$Url,
        [Parameter(Mandatory)] [string]$Destination,
        [string]$ExpectedSha256,
        [string]$ChecksumUrl,
        [string]$UserAgent = 'RtxRemixMinecraft-Installer',
        [int]$MaxRetries = 3
    )
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

    # 调用方没有直接给出摘要时，从配套校验文件读取。
    $sidecarResolved = $false
    if (-not $ExpectedSha256 -and $ChecksumUrl -and -not $script:SkipHashCheck) {
        # 校验文件和主文件使用相同的网络重试策略。
        $sidecarAttempt = 0
        while ($sidecarAttempt -lt $MaxRetries -and -not $sidecarResolved) {
            $sidecarAttempt++
            try {
                $raw = Invoke-WebRequest -Uri $ChecksumUrl -UseBasicParsing -Headers @{ 'User-Agent' = $UserAgent } -ErrorAction Stop
                # Windows PowerShell 5.1 可能返回字节数组，先转换成字符串。
                $content = $raw.Content
                if ($content -is [byte[]]) {
                    $content = [System.Text.Encoding]::UTF8.GetString($content)
                }
                # 接受纯摘要、摘要加文件名、带星号的二进制标记及不同换行符。
                $firstLine = (($content -split "[`r`n]+", 2)[0]).Trim()
                if ($firstLine -match '^([0-9a-fA-F]{64})\b') {
                    $ExpectedSha256 = $Matches[1].ToLowerInvariant()
                    $sidecarResolved = $true
                    Write-Trace "Expected SHA-256 from $ChecksumUrl = $ExpectedSha256"
                } else {
                    Write-Warn "Checksum file at $ChecksumUrl not in expected format (got '$firstLine')."
                    break
                }
            } catch {
                if ($sidecarAttempt -ge $MaxRetries) {
                    Write-Warn "Could not fetch checksum from $ChecksumUrl after $MaxRetries attempts: $($_.Exception.Message)."
                } else {
                    $backoff = [math]::Pow(2, $sidecarAttempt)
                    Write-Warn "Checksum fetch attempt $sidecarAttempt/$MaxRetries failed ($($_.Exception.Message)); retrying in $backoff s..."
                    Start-Sleep -Seconds $backoff
                }
            }
        }

        # 提供了校验文件却未能解析摘要时，必须停止下载流程。
        if (-not $sidecarResolved) {
            if ($script:Unattended) {
                throw "Cannot verify $Url. Checksum sidecar $ChecksumUrl unreachable or malformed. Refusing to download unverified in -Unattended mode. Pass -SkipHashCheck to override (not recommended)."
            }
            Write-Warn "无法读取校验文件，不能确认 $Url 的完整性。"
            if (-not (Confirm-YesNo -Prompt '无法验证下载文件的完整性，仍要继续吗？' -DefaultNo)) {
                throw '已取消下载，未使用无法校验的文件。'
            }
            Write-Warn '已按你的选择跳过完整性校验。'
        }
    }

    $attempt = 0
    while ($true) {
        $attempt++
        try {
            if (Test-Path -LiteralPath $Destination) { Remove-Item -LiteralPath $Destination -Force }
            Invoke-WebRequest -Uri $Url -OutFile $Destination -UseBasicParsing -Headers @{ 'User-Agent' = $UserAgent } -ErrorAction Stop
            break
        } catch {
            $status = $null
            if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
            if ($status -eq 403) {
                # 只有访问 GitHub 时才提示其请求频率限制。
                if ($Url -match 'github\.com|api\.github\.com') {
                    throw "Download denied (HTTP 403) from $Url. On GitHub this usually means the API rate limit was hit; wait ~60 min, use -PrismVersion <ver> to bypass the 'latest' lookup, or set a GITHUB_TOKEN env var for higher limits."
                }
                throw "Download denied (HTTP 403) from $Url : $($_.Exception.Message)"
            }
            if ($status -eq 404 -or $status -eq 410) {
                throw "Artifact not found (HTTP $status) at $Url. Check the pinned version is still published."
            }
            if ($attempt -ge $MaxRetries) {
                throw "Download failed after $MaxRetries attempts from $Url : $($_.Exception.Message)"
            }
            $backoff = [math]::Pow(2, $attempt)
            Write-Warn "Download attempt $attempt/$MaxRetries failed ($($_.Exception.Message)); retrying in $backoff s..."
            Start-Sleep -Seconds $backoff
        }
    }

    if ($script:SkipHashCheck) {
        Write-Warn "-SkipHashCheck was set; $Url was NOT integrity-verified."
        return
    }
    if ($ExpectedSha256) {
        $actual = Get-FileSha256 -Path $Destination
        if ($actual -ne $ExpectedSha256.ToLowerInvariant()) {
            Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
            throw "SHA-256 mismatch on $Url`n  expected: $ExpectedSha256`n  actual:   $actual`nAborting to avoid running untrusted code."
        }
        Write-Trace 'SHA-256 verified OK.'
        return
    }
    # 没有摘要和校验文件时，无人值守安装必须终止。
    if ($script:Unattended) {
        Remove-Item -LiteralPath $Destination -Force -ErrorAction SilentlyContinue
        throw "Refusing to accept $Url in -Unattended mode without integrity verification (no hash or checksum URL available). Pass -SkipHashCheck to override, or fix the caller to supply -ChecksumUrl / -ExpectedSha256."
    }
    Write-Warn "$Url was downloaded without integrity verification (no checksum source available)."
}

# 读取 Windows PE 文件头的 Machine 字段，失败返回 0。
function Get-PeMachine {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return 0 }
    try {
        $fs = [System.IO.File]::OpenRead($Path)
        try {
            $br = [System.IO.BinaryReader]::new($fs)
            $fs.Seek(0x3C, 'Begin') | Out-Null
            $peOffset = $br.ReadInt32()
            $fs.Seek($peOffset + 4, 'Begin') | Out-Null
            return [int]$br.ReadUInt16()
        } finally {
            $fs.Dispose()
        }
    } catch {
        return 0
    }
}

function Get-HostArch {
    # 在 64 位系统的 32 位进程中，优先通过 PROCESSOR_ARCHITEW6432 判断宿主架构。
    if ($env:PROCESSOR_ARCHITEW6432) { return $env:PROCESSOR_ARCHITEW6432 }
    return $env:PROCESSOR_ARCHITECTURE
}

function Get-ExpectedMachineForHost {
    switch (Get-HostArch) {
        'ARM64' { return 0xAA64 }
        'AMD64' { return 0x8664 }
        'IA64'  { return 0x0200 }
        default { return 0x8664 }
    }
}

function Test-HostIsArm64 {
    return (Get-HostArch) -eq 'ARM64'
}

# 查找并验证 Java。
function Get-JavaMajor {
    # 从输出中查找 OpenJDK 或 Java 的版本行，容许环境选项提示出现在版本号之前。
    param([string]$JavaExe)
    if (-not (Test-Path -LiteralPath $JavaExe)) { return 0 }
    try { $out = & $JavaExe -version 2>&1 | Out-String }
    catch { return 0 }
    if ($out -match '(?i)\b(?:openjdk|java)\s+version\s+"(\d+)') { return [int]$Matches[1] }
    return 0
}

function Test-JavaArchMatchesHost {
    param([string]$JavaExe)
    $machine = Get-PeMachine -Path $JavaExe
    return $machine -eq (Get-ExpectedMachineForHost)
}

function Resolve-GameJava {
    param([string]$Path)
    # 安装程序使用 java.exe，游戏使用同目录的 javaw.exe。两者都必须与本机 JNI 桥架构一致。
    if ($Path) {
        $candidate = [IO.Path]::GetFullPath([Environment]::ExpandEnvironmentVariables($Path.Trim().Trim('"')))
        if (Test-Path -LiteralPath $candidate -PathType Container) {
            $candidate = Join-Path $candidate 'bin\java.exe'
        } elseif ([IO.Path]::GetFileName($candidate) -in @('java.exe', 'javaw.exe')) {
            $candidate = Join-Path (Split-Path -Parent $candidate) 'java.exe'
        } else {
            throw '请指定 Java 安装目录、java.exe 或 javaw.exe。'
        }
        $candidates = @($candidate)
    } else {
        $candidates = @(Join-Path $script:MANAGED_JDK_DIR 'bin\java.exe')
        if ($env:JAVA_HOME) { $candidates += Join-Path $env:JAVA_HOME 'bin\java.exe' }
        $onPath = Get-Command java.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($onPath) { $candidates += $onPath.Source }
    }
    foreach ($exe in $candidates | Select-Object -Unique) {
        $javaw = Join-Path (Split-Path -Parent $exe) 'javaw.exe'
        if ((Test-JavaArchMatchesHost $exe) -and (Test-JavaArchMatchesHost $javaw) -and
            (Get-JavaMajor $exe) -eq $script:JAVA_TARGET) {
            return $exe
        }
    }
    if ($Path) {
        throw "无法使用 $Path。需要 Windows $(Get-HostArch) 版 Java $($script:JAVA_TARGET)，且 bin 目录应同时包含 java.exe 和 javaw.exe。"
    }
}

function Select-GameJava {
    param([string]$Preferred, [switch]$Unattended)
    if ($Preferred) { return Resolve-GameJava -Path $Preferred }
    $detected = Resolve-GameJava
    if ($Unattended) { return $detected }
    $hint = if ($detected) { $detected } else { '下载并校验 Eclipse Temurin，约 200 MB' }
    $choice = Invoke-Menu -Title "  选择游戏使用的 Java $($script:JAVA_TARGET)（$(Get-HostArch)）" -Items @(
        [pscustomobject]@{ Label = '自动配置'; Hint = $hint; Value = 'Auto' }
        [pscustomobject]@{ Label = '指定本地 Java'; Hint = '输入 Java 安装目录或程序路径'; Value = 'Manual' }
    )
    if (-not $choice) { throw 'Cancelled by user.' }
    if ($choice -eq 'Auto') { return $detected }
    while ($true) {
        $entered = Read-Host '  请输入 Java 路径，直接回车取消'
        if ([string]::IsNullOrWhiteSpace($entered)) { throw 'Cancelled by user.' }
        try { return Resolve-GameJava -Path $entered } catch { Write-Warn $_.Exception.Message }
    }
}

function Install-ManagedJdk {
    # 选择与本机架构匹配的 Windows JDK，避免启动器附带的旧运行库被优先加载。
    $jdkArch   = if (Test-HostIsArm64) { 'aarch64' } else { 'x64' }
    $assetUrl  = "https://api.adoptium.net/v3/assets/latest/$($script:JAVA_TARGET)/hotspot?architecture=$jdkArch&image_type=jdk&os=windows&vendor=eclipse"
    $binaryUrl = "https://api.adoptium.net/v3/binary/latest/$($script:JAVA_TARGET)/ga/windows/$jdkArch/jdk/hotspot/normal/eclipse"
    $zip       = New-SessionTempPath "adoptium-jdk-$($script:JAVA_TARGET).zip"
    $staging   = New-SessionTempPath "adoptium-jdk-$($script:JAVA_TARGET)-extract"

    Write-Info "正在下载 Eclipse Temurin JDK $($script:JAVA_TARGET)（$jdkArch，约 200 MB）。"
    Write-Info "安装位置为 $($script:MANAGED_JDK_DIR)，仅用于当前用户。"

    # 同时取下载链接和校验值，避免恰逢发布新版本时两次查询得到不同的二进制文件。
    $expectedSha = $null
    if (-not $script:SkipHashCheck) {
        try {
            [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
            $assets = Invoke-RestMethod -Uri $assetUrl -UseBasicParsing -Headers @{ 'User-Agent' = 'RtxRemixMinecraft-Installer' } -ErrorAction Stop
            $pkg = $assets | ForEach-Object { $_.binary } | Where-Object {
                $_.image_type -eq 'jdk' -and $_.os -eq 'windows' -and $_.architecture -eq $jdkArch
            } | Select-Object -First 1
            if ($pkg.package.checksum -notmatch '^[0-9a-fA-F]{64}$' -or $pkg.package.link -notmatch '^https://') {
                throw 'Adoptium 未提供有效的 HTTPS 下载链接和 SHA-256 校验值。'
            }
            $expectedSha = $pkg.package.checksum
            $binaryUrl = $pkg.package.link
        } catch {
            throw "无法验证 JDK 安装包。请检查网络或用 -JavaPath 指定本地 Java $($script:JAVA_TARGET)。$($_.Exception.Message)"
        }
    }
    Invoke-VerifiedDownload -Url $binaryUrl -Destination $zip -ExpectedSha256 $expectedSha

    Write-Info '正在解压安装包。'
    if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
    try {
        Expand-Archive -LiteralPath $zip -DestinationPath $staging -Force -ErrorAction Stop
    } catch {
        throw "解压 JDK $($script:JAVA_TARGET) 失败。$($_.Exception.Message)"
    }
    $nested = Get-ChildItem -LiteralPath $staging -Directory | Select-Object -First 1
    if (-not $nested) { throw 'JDK 压缩包解压后没有顶层目录，请检查文件格式。' }
    # 新 JDK 须先通过版本和架构校验。若原目录存在，保留备份以便回退。
    $null = Resolve-GameJava -Path $nested.FullName
    $parent = Split-Path -Parent $script:MANAGED_JDK_DIR
    [void][IO.Directory]::CreateDirectory($parent)
    $backup = "$($script:MANAGED_JDK_DIR).backup-$([guid]::NewGuid().ToString('N'))"
    if (Test-Path -LiteralPath $script:MANAGED_JDK_DIR) {
        [IO.Directory]::Move($script:MANAGED_JDK_DIR, $backup)
    }
    try {
        Move-Item -LiteralPath $nested.FullName -Destination $script:MANAGED_JDK_DIR -ErrorAction Stop
    } catch {
        if ((Test-Path -LiteralPath $backup) -and -not (Test-Path -LiteralPath $script:MANAGED_JDK_DIR)) {
            [IO.Directory]::Move($backup, $script:MANAGED_JDK_DIR)
        }
        throw
    }
    if (Test-Path -LiteralPath $backup) { Write-Info "旧 Java 目录已备份到 $backup" }
    Write-Info "JDK $($script:JAVA_TARGET) 已安装到 $($script:MANAGED_JDK_DIR)"
}

# 检测启动器。
function Find-PrismExe {
    # 在 PATH 和 Prism 的常见安装位置查找程序，不包含本工具管理的便携版。
    $onPath = Get-Command prismlauncher -ErrorAction SilentlyContinue
    $candidates = @(
        $(if ($onPath) { $onPath.Source }),
        (Join-Path $env:LOCALAPPDATA 'Programs\PrismLauncher\prismlauncher.exe'),
        (Join-Path $env:ProgramFiles 'PrismLauncher\prismlauncher.exe')
    )
    $found = $candidates | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
    if ($found) { return $found }
    $menus = @(
        (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs'),
        (Join-Path $env:ProgramData 'Microsoft\Windows\Start Menu\Programs')
    )
    foreach ($menu in $menus) {
        foreach ($lnk in @(Get-ChildItem -LiteralPath $menu -Filter 'Prism*.lnk' -Recurse -ErrorAction SilentlyContinue)) {
            try {
                $target = (New-Object -ComObject WScript.Shell).CreateShortcut($lnk.FullName).TargetPath
                if ($target -and $target -like '*prismlauncher.exe' -and (Test-Path -LiteralPath $target)) { return $target }
            } catch { Write-Trace "Unreadable shortcut $($lnk.FullName): $($_.Exception.Message)" }
        }
    }
    return $null
}

function Get-PrismDataDirForExe {
    # 存在 portable.txt 时数据与程序同目录，否则使用用户数据目录。
    param([string]$Exe)
    $folder = Split-Path -Parent $Exe
    if (Test-Path -LiteralPath (Join-Path $folder 'portable.txt')) { return $folder }
    return Join-Path $env:APPDATA 'PrismLauncher'
}

function Read-PrismDataDirRecord {
    # 找回先前在向导里手动指定且确实安装过实例的数据目录。
    if (-not (Test-Path -LiteralPath $script:PRISM_DATA_DIR_RECORD)) { return $null }
    $dir = [System.IO.File]::ReadAllText($script:PRISM_DATA_DIR_RECORD).Trim()
    # 无法访问网络共享时，指定 Container 类型可能抛出异常。
    if ($dir -and (Test-Path -LiteralPath $dir)) { return $dir }
    return $null
}

function Get-MsProfileFiles {
    $root = Join-Path $env:APPDATA '.minecraft'
    foreach ($store in @('Classic', 'Store')) {
        if ($ProfileStore -and $store -ne $ProfileStore) { continue }
        $file = if ($store -eq 'Classic') { 'launcher_profiles.json' } else { 'launcher_profiles_microsoft_store.json' }
        $path = Join-Path $root $file
        if (Test-Path -LiteralPath $path -PathType Leaf) {
            [pscustomobject]@{ Store = $store; Path = $path }
        }
    }
}

function Get-MsLauncherProfilesPath {
    if ($script:MS_TARGET) { return $script:MS_TARGET.Path }
    $files = @(Get-MsProfileFiles)
    if ($files.Count -gt 1) { throw '存在两份官方启动器配置，请用 -ProfileStore Classic 或 -ProfileStore Store 明确指定。' }
    if ($files.Count) { return $files[0].Path }
    return Join-Path $env:APPDATA '.minecraft\launcher_profiles.json'
}

function Read-MsProfiles {
    param([string]$Path)
    try {
        $json = [IO.File]::ReadAllText($Path, [Text.UTF8Encoding]::new($false, $true)) | ConvertFrom-Json -ErrorAction Stop
        if ($json -isnot [pscustomobject]) { throw '配置文件必须是 JSON 对象。' }
        if (-not $json.PSObject.Properties['profiles']) {
            $json | Add-Member -NotePropertyName profiles -NotePropertyValue ([pscustomobject]@{})
        } elseif ($json.profiles -isnot [pscustomobject]) {
            throw 'profiles 必须是 JSON 对象。'
        }
        return $json
    } catch {
        throw "无法读取启动器配置 $Path。请在官方启动器中检查安装配置。$($_.Exception.Message)"
    }
}

function Get-LauncherState {
    # 显式指定的数据目录优先，其次查找历史记录，再尝试自动检测。
    $dataDir      = $null
    $hasPrism     = $false
    if ($PrismDataDir) {
        if (Test-Path -LiteralPath $PrismDataDir) {
            $hasPrism = $true
            $dataDir = (Resolve-Path -LiteralPath $PrismDataDir).ProviderPath
            Write-Trace "Prism data dir overridden to: $dataDir"
        } else {
            if ($script:Unattended) {
                throw "-PrismDataDir path does not exist: $PrismDataDir"
            }
            Write-Warn "-PrismDataDir path does not exist: $PrismDataDir (ignoring; will fall back to auto-detection)"
        }
    }
    if (-not $hasPrism) {
        $recorded = Read-PrismDataDirRecord
        if ($recorded) {
            $hasPrism = $true
            $dataDir = $recorded
        }
    }
    if (-not $hasPrism -and (Test-Path -LiteralPath (Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe'))) {
        $hasPrism = $true
        $dataDir = $script:PRISM_PORTABLE_DIR
    }
    if (-not $hasPrism) {
        $exe = Find-PrismExe
        if ($exe) {
            # 卸载 Prism 后可能残留数据目录，因此以可执行文件为准。
            $hasPrism = $true
            $dataDir = Get-PrismDataDirForExe -Exe $exe
        }
    }
    $hasMs = @(Get-MsProfileFiles).Count -gt 0
    return [pscustomobject]@{
        HasPrism     = $hasPrism
        HasMs        = $hasMs
        PrismDataDir = $dataDir
    }
}

function Get-PrismInstancesDir {
    param([Parameter(Mandatory)] [string]$DataDir)
    $default = Join-Path $DataDir 'instances'
    $config = Join-Path $DataDir 'prismlauncher.cfg'
    if (-not (Test-Path -LiteralPath $config -PathType Leaf)) { return $default }
    try {
        $line = [IO.File]::ReadAllLines($config) |
            Where-Object { $_ -match '^InstanceDir=' } |
            Select-Object -First 1
        if (-not $line) { return $default }
        $value = ($line.Substring('InstanceDir='.Length)).Trim().Trim('"')
        if (-not $value) { return $default }
        if ([IO.Path]::IsPathRooted($value)) { return $value }
        return Join-Path $DataDir $value
    } catch {
        Write-Trace "Could not read Prism InstanceDir from ${config}: $($_.Exception.Message)"
        return $default
    }
}

function Get-PrismInstanceDir {
    param(
        [Parameter(Mandatory)] [string]$DataDir,
        [string]$InstanceName = $script:PRISM_INSTANCE_NAME
    )
    return Join-Path (Get-PrismInstancesDir -DataDir $DataDir) $InstanceName
}

function Get-McDirForLauncher {
    param(
        [string]$Launcher,
        [string]$PrismDataDir,
        [string]$ModLoader
    )
    if ($Launcher -eq 'Prism') {
        return Join-Path (Get-PrismInstanceDir -DataDir $PrismDataDir) '.minecraft'
    }
    if ($ModLoader) { return Get-MsProfileGameDir -ModLoader $ModLoader }
    return Join-Path $env:APPDATA '.minecraft'
}

function Get-ContentOnlyMcDir {
    # 仅安装资源包或世界时，从 Prism 实例或官方启动器的配置读取游戏目录。
    param([ValidateSet('Prism', 'Microsoft')] [string]$Launcher, [string]$PrismDataDir, [string]$ModLoader)
    if ($Launcher -eq 'Prism' -and -not $PrismDataDir) { return $null }
    $mcDir = Get-McDirForLauncher -Launcher $Launcher -PrismDataDir $PrismDataDir -ModLoader $ModLoader
    if (Test-Path -LiteralPath $mcDir -PathType Container) { return $mcDir }
    return $null
}

function Get-InstalledModVersion {
    param([string]$McDir, [string]$ModLoader)
    if (-not (Test-Path -LiteralPath $McDir)) { return $null }
    $modsDir = Join-Path $McDir 'mods'
    if (-not (Test-Path -LiteralPath $modsDir)) { return $null }
    $jars = @(Get-ChildItem -LiteralPath $modsDir -Filter 'rtx-remix-renderer-*.jar' -ErrorAction SilentlyContinue |
        Where-Object {
            $artifactLoader = Get-ModArtifactLoader -FileName $_.Name
            if (-not $artifactLoader) { return $false }
            return (-not $ModLoader) -or $artifactLoader -eq (Get-LoaderProvider -ModLoader $ModLoader).DisplayName
        })
    if ($jars.Count -gt 1) { return "(ambiguous: $(($jars.Name | Sort-Object) -join ', '))" }
    if ($jars.Count -eq 1) { return $jars[0].Name }
    return $null
}

function Get-DistModJar {
    param([Parameter(Mandatory)] [string]$ModLoader)
    # 每个加载器目录只接受一个主组件，排除源码等附加文件。
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $path = Join-Path $script:SCRIPT_DIR $provider.ArtifactDirectory
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    # 加载器目录决定组件归属，兼容旧 Forge 组件的文件名。
    $candidates = @(Get-ChildItem -LiteralPath $path -Filter 'rtx-remix-renderer-*.jar' |
        Where-Object { $_.Name -notmatch '-(sources|dev|javadoc)\.jar$' })
    if ($candidates.Count -eq 0) { return $null }
    if ($candidates.Count -gt 1) {
        $names = ($candidates | Select-Object -ExpandProperty Name) -join ', '
        throw "More than one mod JAR is in ${path}: $names. A download carries exactly one $ModLoader JAR. Extract the download into an empty folder and run the installer again."
    }
    return $candidates[0].FullName
}

function Get-PrismLoader {
    param([string]$DataDir, [string]$InstanceName = $script:PRISM_INSTANCE_NAME)
    if (-not $DataDir) { return $null }
    $pack = Join-Path (Get-PrismInstanceDir -DataDir $DataDir -InstanceName $InstanceName) 'mmc-pack.json'
    if (-not (Test-Path -LiteralPath $pack -PathType Leaf)) { return $null }
    try {
        $json = [IO.File]::ReadAllText($pack, [Text.UTF8Encoding]::new($false)) | ConvertFrom-Json -ErrorAction Stop
        $found = @($script:LOADER_CATALOG.Values | Where-Object {
            $uid = $_.PrismUid
            [bool]($json.components | Where-Object { $_.uid -eq $uid })
        })
        if ($found.Count -gt 1) { return 'Ambiguous' }
        if ($found.Count -eq 1) { return $found[0].DisplayName }
    } catch { return 'Ambiguous' }
    return $null
}

function Get-MsProfileMatches {
    param([string]$ModLoader, [pscustomobject]$Profiles)
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $mc = [regex]::Escape($script:MC_VERSION)
    foreach ($property in $Profiles.PSObject.Properties) {
        $id = [string]$property.Value.lastVersionId
        # Fabric、Forge 的安装 ID 包含游戏版本。NeoForge 的 ID 只有加载器版本，必须与发行包完全匹配。
        if ($id -eq $provider.VersionId -or
            ($provider.Id -eq 'fabric' -and $id -match "^fabric-loader-(?:\d+(?:\.\d+)+-)?$mc$") -or
            ($provider.Id -eq 'forge' -and $id -match "^$mc-forge-\d+(?:\.\d+)+$")) {
            $property
        }
    }
}

function Get-MsGameDirectory {
    param([pscustomobject]$Profile)
    if (-not $Profile -or [string]::IsNullOrWhiteSpace($Profile.gameDir)) {
        return Join-Path $env:APPDATA '.minecraft'
    }
    $dir = [Environment]::ExpandEnvironmentVariables([string]$Profile.gameDir)
    if ($dir -notmatch '^(?:[a-z]:[\\/]|\\\\[^\\]+\\[^\\]+\\)' -or $dir -match '%[^%]+%') {
        throw "官方启动器的游戏目录必须是有效的绝对路径，请先检查 gameDir（$dir）。"
    }
    $dir = [IO.Path]::GetFullPath($dir)
    if ($dir -eq [IO.Path]::GetPathRoot($dir)) { throw '不能将根目录用作游戏目录。' }
    return $dir
}

function Select-MsTarget {
    param([string]$ModLoader, [switch]$Unattended)
    $files = @(Get-MsProfileFiles)
    if (-not $files.Count) { throw '请先运行一次官方启动器并退出，再安装。' }
    if ($files.Count -gt 1) {
        if ($Unattended) { throw '存在两份官方启动器配置，请指定 -ProfileStore Classic 或 -ProfileStore Store。' }
        $stores = @(foreach ($file in $files) {
            $name = if ($file.Store -eq 'Store') { '微软商店版' } else { '经典版' }
            [pscustomobject]@{ Label = $name; Hint = [IO.Path]::GetFileName($file.Path); Value = $file.Path }
        })
        $path = Invoke-Menu -Title '  选择官方启动器使用的配置文件' -Items $stores
        if (-not $path) { throw 'Cancelled by user.' }
    } else {
        $path = $files[0].Path
    }
    $profiles = (Read-MsProfiles -Path $path).profiles
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $available = @(Get-MsProfileMatches -ModLoader $ModLoader -Profiles $profiles)
    if ($ProfileId) {
        if ($ProfileId -notin $available.Name) { throw "指定的 -ProfileId 与 Minecraft $($script:MC_VERSION) 的 $ModLoader 配置不匹配。" }
        $key = $ProfileId
    } elseif ($available.Count -gt 1) {
        if ($Unattended) { throw "存在多个匹配的配置，请用 -ProfileId 选择其中一个。可选值为 $($available.Name -join '、')。" }
        $items = @(foreach ($entry in $available) {
            $label = if ($entry.Value.name) { $entry.Value.name } else { $entry.Name }
            [pscustomobject]@{ Label = $label; Hint = "$($entry.Name)  $($entry.Value.gameDir)"; Value = $entry.Name }
        })
        $key = Invoke-Menu -Title "  选择 Minecraft $($script:MC_VERSION) 的 $ModLoader 安装配置" -Items $items
        if (-not $key) { throw 'Cancelled by user.' }
    } elseif ($available.Count -eq 1) {
        $key = $available[0].Name
    } else {
        $key = $provider.MicrosoftProfileKey
        if ($profiles.PSObject.Properties[$key]) { throw "配置名 $key 已被其他版本占用，请先在启动器中检查。" }
    }
    $profile = $profiles.$key
    $script:MS_TARGET = [pscustomobject]@{
        Path    = $path
        Key     = $key
        Name    = if ($profile.name) { $profile.name } else { $provider.MicrosoftProfileName }
        GameDir = Get-MsGameDirectory -Profile $profile
        Version = $profile.lastVersionId
    }
}

function Get-MsProfileKey {
    param([Parameter(Mandatory)] [string]$ModLoader, [pscustomobject]$Profiles)
    if ($script:MS_TARGET) { return $script:MS_TARGET.Key }
    $available = @(Get-MsProfileMatches -ModLoader $ModLoader -Profiles $Profiles)
    if ($available.Count -gt 1) { throw '检测到多个匹配配置，请先选择目标安装配置。' }
    if ($available.Count) { return $available[0].Name }
    return (Get-LoaderProvider -ModLoader $ModLoader).MicrosoftProfileKey
}

function Get-MsProfileGameDir {
    param([Parameter(Mandatory)] [string]$ModLoader)
    if ($script:MS_TARGET) { return $script:MS_TARGET.GameDir }
    $path = Get-MsLauncherProfilesPath
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return Join-Path $env:APPDATA '.minecraft' }
    $profiles = (Read-MsProfiles -Path $path).profiles
    $key = Get-MsProfileKey -ModLoader $ModLoader -Profiles $profiles
    return Get-MsGameDirectory -Profile $profiles.$key
}

# 终端交互控件。
function Read-KeyRaw {
    return [Console]::ReadKey($true)
}

function Test-KeyAvailable {
    return [Console]::KeyAvailable
}

function Clear-QueuedKeys {
    # 丢弃下载时提前按下的键和上次回答后残留的回车。
    while (Test-KeyAvailable) { $null = Read-KeyRaw }
}

function Invoke-Menu {
    <#
      方向键菜单。每项包含标签、说明、返回值和禁用状态。跳过禁用项，按 Esc 取消。
    #>
    param(
        [Parameter(Mandatory)] [string]$Title,
        [Parameter(Mandatory)] [array]$Items,
        [string]$Footer = '  ↑ ↓ 移动    回车选择    Esc 或 Q 退出',
        # 每帧从窗口左上角重新绘制标题，避免与菜单重叠。
        [scriptblock]$Header,
        # 首选指定值对应的可用项，否则使用第一个可用项。
        [string]$Selected
    )
    if (-not $Header) {
        [Console]::Write("$ESC[?1049h")
        try { return Invoke-Menu -Title $Title -Items $Items -Footer $Footer -Header {} -Selected $Selected }
        finally { [Console]::Write("$ESC[?1049l") }
    }
    # 从选中项开始，禁用项不能获得焦点。
    $idx = -1
    for ($i = 0; $i -lt $Items.Count; $i++) {
        $d = $Items[$i].PSObject.Properties['Disabled'] -and $Items[$i].Disabled
        if ($d) { continue }
        if ($idx -lt 0) { $idx = $i }
        if ($Selected -and "$($Items[$i].Value)" -eq $Selected) { $idx = $i; break }
    }
    if ($idx -lt 0) { $idx = 0 }
    while ($true) {
        [Console]::Write("$ESC[H")
        # 标题与菜单超出窗口高度时裁切标题，避免滚动。
        $winWidth  = try { [Console]::WindowWidth }  catch { 120 }
        $winHeight = try { [Console]::WindowHeight } catch { 50 }
        $budget = $winHeight - ($Items.Count + 4) - 1
        $rows = 0
        foreach ($l in @(& $Header 6>&1 | ForEach-Object { "$_" })) {
            $rows += [math]::Max(1, [math]::Ceiling((Get-DisplayWidth $l) / [math]::Max($winWidth, 1)))
            if ($rows -gt $budget) { break }
            Write-Host "$l$ESC[K"
        }
        # 每行末尾清除余下字符，防止较短的文字留下残影。
        Write-Host "$Title$ESC[K"
        Write-Host "$ESC[K"
        for ($i = 0; $i -lt $Items.Count; $i++) {
            $it = $Items[$i]
            $disabled = $it.PSObject.Properties['Disabled'] -and $it.Disabled
            if ($disabled) {
                $marker = ' '
                $labelStyled = "$($script:C_GRAY)$($it.Label)$($script:C_RESET)"
            } elseif ($i -eq $idx) {
                $marker = "$($script:C_NVGREEN)$([char]0x25B8)$($script:C_RESET)"
                $labelStyled = "$($script:C_BOLD)$($script:C_LIGHTGREEN)$($it.Label)$($script:C_RESET)"
            } else {
                $marker = ' '
                $labelStyled = "$($script:C_LIGHTYELLOW)$($it.Label)$($script:C_RESET)"
            }
            $line = "    $marker $labelStyled"
            if ($it.Hint) {
                $padTo = 32
                $line += ' ' * [math]::Max(1, $padTo - (Get-DisplayWidth $it.Label))
                $hintColor = if ($disabled) { $script:C_GRAY } else { $script:C_DIM }
                $line += "$hintColor$($it.Hint)$($script:C_RESET)"
            }
            Write-Host "$line$ESC[K"
        }
        Write-Host "$ESC[K"
        Write-Host "$Footer$ESC[K"
        [Console]::Write("$ESC[0J")
        # 窗口尺寸变化后完全重绘，清理终端自动换行造成的错位。
        $size = "$([Console]::WindowWidth)x$([Console]::WindowHeight)"
        while (-not [Console]::KeyAvailable) {
            Start-Sleep -Milliseconds 20
            if ("$([Console]::WindowWidth)x$([Console]::WindowHeight)" -ne $size) { break }
        }
        if (-not [Console]::KeyAvailable) {
            [Console]::Write("$ESC[2J")
            continue
        }

        $key = Read-KeyRaw
        switch ($key.Key) {
            ([ConsoleKey]::UpArrow) {
                # 向上查找可用项，抵达边界时保持原位。
                $ni = $idx - 1
                while ($ni -ge 0 -and $Items[$ni].PSObject.Properties['Disabled'] -and $Items[$ni].Disabled) { $ni-- }
                if ($ni -ge 0) { $idx = $ni }
            }
            ([ConsoleKey]::DownArrow) {
                $ni = $idx + 1
                while ($ni -lt $Items.Count -and $Items[$ni].PSObject.Properties['Disabled'] -and $Items[$ni].Disabled) { $ni++ }
                if ($ni -lt $Items.Count) { $idx = $ni }
            }
            ([ConsoleKey]::Enter) {
                $d = $Items[$idx].PSObject.Properties['Disabled'] -and $Items[$idx].Disabled
                if (-not $d) { return $Items[$idx].Value }
            }
            ([ConsoleKey]::Escape) { return $null }
            ([ConsoleKey]::Q)      { return $null }
            default {
                # 数字快捷键从 1 开始，内部下标从 0 开始。忽略禁用项。
                if ($key.KeyChar -match '^[1-9]$') {
                    $n = [int]$key.KeyChar.ToString() - 1
                    if ($n -lt $Items.Count) {
                        $d = $Items[$n].PSObject.Properties['Disabled'] -and $Items[$n].Disabled
                        if (-not $d) { return $Items[$n].Value }
                    }
                }
            }
        }
    }
}

function Confirm-YesNo {
    param([string]$Prompt, [switch]$DefaultNo)
    $yn = if ($DefaultNo) { '[y/N]' } else { '[Y/n]' }
    while ($true) {
        Write-Host ''
        Write-Host -NoNewline "  $Prompt $yn "
        $key = Read-KeyRaw
        Write-Host $key.KeyChar
        if ($key.KeyChar -eq 'y' -or $key.KeyChar -eq 'Y') { return $true }
        if ($key.KeyChar -eq 'n' -or $key.KeyChar -eq 'N') { return $false }
        if ($key.Key -eq [ConsoleKey]::Enter) { return (-not $DefaultNo) }
        # Esc 始终取消，不提交更改。
        if ($key.Key -eq [ConsoleKey]::Escape) { return $false }
    }
}

# 主菜单上方的环境检测摘要。
function Get-DetectedState {
    <#
      收集主页需要的系统、Java、启动器、加载器和模组状态。
    #>
    $state = Get-LauncherState
    $onPath = Get-Command java -ErrorAction SilentlyContinue
    $javaPath      = if ($onPath) { $onPath.Source } else { $null }
    $javaPathMajor = if ($javaPath) { Get-JavaMajor $javaPath } else { 0 }
    $managed       = Join-Path $script:MANAGED_JDK_DIR 'bin\java.exe'
    $javaManaged   = if (Test-Path -LiteralPath $managed) { $managed } else { $null }
    $javaManagedMajor = if ($javaManaged) { Get-JavaMajor $javaManaged } else { 0 }

    # 检查官方启动器随附的 Mojang Java 运行环境。
    $javaMsLauncher = $null
    $javaMsLauncherMajor = 0
    if ($state.HasMs) {
        $runtimeRoots = @(
            (Join-Path $env:LOCALAPPDATA 'Packages\Microsoft.4297127D64EC6_8wekyb3d8bbwe\LocalCache\Local\runtime'),
            'C:\Program Files (x86)\Minecraft Launcher\runtime',
            'C:\Program Files\Minecraft Launcher\runtime'
        )
        # 先检查较新的运行环境，最终以程序实际报告的版本为准。
        $components = @('java-runtime-delta', 'java-runtime-gamma', 'java-runtime-beta', 'java-runtime-alpha', 'jre-legacy')
        foreach ($root in $runtimeRoots) {
            if (-not (Test-Path -LiteralPath $root)) { continue }
            foreach ($comp in $components) {
                $c = Join-Path $root "$comp\windows-x64\$comp\bin\java.exe"
                if (Test-Path -LiteralPath $c) {
                    $javaMsLauncher = $c
                    $javaMsLauncherMajor = Get-JavaMajor $c
                    break
                }
            }
            if ($javaMsLauncher) { break }
        }
    }

    # 官方启动器需要同时存在版本目录和可见配置。
    $msLoaderState = [ordered]@{}
    if ($state.HasMs) {
        $installedProfiles = @()
        $stores = @(foreach ($file in Get-MsProfileFiles) {
            try { (Read-MsProfiles -Path $file.Path).profiles } catch { Write-Warn $_.Exception.Message }
        })
        foreach ($provider in $script:LOADER_CATALOG.Values) {
            $hasVersion = Test-Path -LiteralPath (Join-Path $env:APPDATA ".minecraft\versions\$($provider.VersionId)\$($provider.VersionId).json") -PathType Leaf
            $hasProfile = $false
            foreach ($profiles in $stores) {
                foreach ($match in Get-MsProfileMatches -ModLoader $provider.DisplayName -Profiles $profiles) {
                    if ($match.Value.lastVersionId -eq $provider.VersionId) { $hasProfile = $true }
                    try { $dir = Get-MsGameDirectory -Profile $match.Value } catch { Write-Warn $_.Exception.Message; continue }
                    $v = Get-InstalledModVersion -McDir $dir -ModLoader $provider.DisplayName
                    if ($v) {
                        $installedProfiles += [pscustomobject]@{ Loader = $provider.DisplayName; Jar = $v; McDir = $dir }
                    }
                }
            }
            $msLoaderState[$provider.Id] = [pscustomobject]@{
                VersionDir = $hasVersion
                Profile = $hasProfile
                Ready = $hasVersion -and $hasProfile
            }
        }
    }

    $prismLoader = $null
    if ($state.HasPrism -and $state.PrismDataDir) {
        $prismLoader = Get-PrismLoader -DataDir $state.PrismDataDir
    }

    $mods = @{}
    $modLoaders = @{}
    $prismLegacyInstalled = $false
    if ($state.HasPrism -and $state.PrismDataDir) {
        $dir = Get-McDirForLauncher -Launcher 'Prism' -PrismDataDir $state.PrismDataDir
        $v = Get-InstalledModVersion -McDir $dir
        if ($v) {
            $mods['Prism'] = $v
            $modLoaders['Prism'] = if (Test-LoaderName $prismLoader) { $prismLoader } else {
                $fromArtifact = Get-ModArtifactLoader -FileName $v
                if ($fromArtifact) { $fromArtifact } else { 'Ambiguous' }
            }
        }
        # 同时识别旧实例名称下的模组。
        foreach ($legacyName in $script:PRISM_INSTANCE_LEGACY_NAMES) {
            $legacyDir = Join-Path (Get-PrismInstanceDir -DataDir $state.PrismDataDir -InstanceName $legacyName) '.minecraft'
            if (-not (Test-Path -LiteralPath $legacyDir)) { continue }
            $vLegacy = Get-InstalledModVersion -McDir $legacyDir
            if ($vLegacy) {
                $prismLegacyInstalled = $true
                $slot = "Prism (legacy: $legacyName)"
                $mods[$slot] = $vLegacy
                $legacyLoader = Get-PrismLoader -DataDir $state.PrismDataDir -InstanceName $legacyName
                $modLoaders[$slot] = if ($legacyLoader) { $legacyLoader } else { 'Ambiguous' }
            }
        }
    }
    if ($state.HasMs) {
        $installedProfiles = @($installedProfiles | Sort-Object Loader, McDir -Unique)
        if ($installedProfiles.Count -eq 1) {
            $mods['Microsoft'] = $installedProfiles[0].Jar
            $modLoaders['Microsoft'] = $installedProfiles[0].Loader
        } elseif ($installedProfiles.Count -gt 1) {
            $mods['Microsoft'] = "(multiple: $(($installedProfiles.Jar | Sort-Object -Unique) -join ', '))"
            $modLoaders['Microsoft'] = 'Ambiguous'
        }
    }

    $packages = @{}
    foreach ($loader in Get-LoaderDisplayNames) {
        try {
            $p = Get-DistModJar -ModLoader $loader
            if ($p) { $packages[$loader] = (Get-LoaderProvider -ModLoader $loader).InstalledJar }
        } catch {
            $packages[$loader] = '(ambiguous, see Install)'
        }
    }
    $packageMod = if ($packages.Count -eq 1) { @($packages.Values)[0] } elseif ($packages.Count -eq 0) { $null } else { '(loader-specific)' }

    return [pscustomobject]@{
        HostArch             = Get-HostArch
        JavaOnPath           = $javaPath
        JavaOnPathMajor      = $javaPathMajor
        JavaManaged          = $javaManaged
        JavaManagedMajor     = $javaManagedMajor
        JavaMsLauncher       = $javaMsLauncher
        JavaMsLauncherMajor  = $javaMsLauncherMajor
        HasPrism             = $state.HasPrism
        PrismDataDir         = $state.PrismDataDir
        PrismIsPortable      = ($state.PrismDataDir -eq $script:PRISM_PORTABLE_DIR)
        HasMs                = $state.HasMs
        PrismLoader          = $prismLoader
        MsLoaderState        = $msLoaderState
        ModInstalled         = $mods
        ModLoaders           = $modLoaders
        ModPackage           = $packageMod
        ModPackages          = $packages
        PrismLegacyInstalled = $prismLegacyInstalled
    }
}

function Get-InstallStatus {
    <#
      将检测结果归纳为一个操作名称，供主菜单选择默认项。
    #>
    param([pscustomobject]$State)
    if ($State.PSObject.Properties['ModPackages'] -and $State.PSObject.Properties['ModLoaders']) {
        if (@($State.ModPackages.Values | Where-Object { $_ -like '(ambiguous*' }).Count -gt 0) {
            return 'ambiguous-package'
        }
        if ($State.ModPackages.Count -eq 0) { return 'no-package' }
        if ($State.ModInstalled.Count -eq 0) { return 'install' }
        $anyDiff = $false
        $anyMatch = $false
        foreach ($launcher in $State.ModInstalled.Keys) {
            $loader = $State.ModLoaders[$launcher]
            if (-not $loader -or $loader -eq 'Ambiguous' -or -not $State.ModPackages.ContainsKey($loader)) {
                $anyDiff = $true
            } elseif ($State.ModInstalled[$launcher] -eq $State.ModPackages[$loader]) {
                $anyMatch = $true
            } else {
                $anyDiff = $true
            }
        }
        if ($anyDiff) { return 'upgrade' }
        if ($anyMatch) { return 'repair' }
        return 'install'
    }
    if (-not $State.ModPackage -or $State.ModPackage -like '(ambiguous*') { return 'no-package' }
    if ($State.ModInstalled.Count -eq 0) { return 'install' }
    $anyDiff = $false
    $anyMatch = $false
    foreach ($v in $State.ModInstalled.Values) {
        if ($v -eq $State.ModPackage) { $anyMatch = $true } else { $anyDiff = $true }
    }
    if ($anyDiff)  { return 'upgrade' }
    if ($anyMatch) { return 'repair' }
    return 'install'
}

function Write-DetectedStateBlock {
    <#
      按两列显示检测结果，长路径可折行，续行对齐到值所在列。
    #>
    param([pscustomobject]$State)
    # 按终端列数对齐中文与英文标签。
    $KEY_COL = 16
    function _fmtKey([string]$key) {
        return "  $($script:C_DIM)$key$(' ' * [math]::Max(1, $KEY_COL - (Get-DisplayWidth $key)))$($script:C_RESET)"
    }
    # 把换行后的内容与第一行的值对齐。
    $CONT = '  ' + (' ' * $KEY_COL)

    # 系统信息。
    Write-Host "$(_fmtKey '系统')$($State.HostArch) (Windows)"

    # Java 运行环境。
    $javaParts = @()
    if ($State.JavaOnPath -and $State.JavaOnPathMajor -gt 0) {
        $javaParts += "PATH java $($State.JavaOnPathMajor) ($($State.JavaOnPath))"
    }
    if ($State.JavaManaged -and $State.JavaManagedMajor -gt 0) {
        $javaParts += "向导安装的 JDK $($State.JavaManagedMajor)"
    }
    if ($State.JavaMsLauncher -and $State.JavaMsLauncherMajor -gt 0) {
        $javaParts += "官方启动器自带 Java $($State.JavaMsLauncherMajor)"
    }
    if ($javaParts.Count -eq 0) { $javaParts += "$($script:C_YELLOW)未检测到$($script:C_RESET)" }
    Write-Host "$(_fmtKey 'Java:')$($javaParts -join ' + ')"

    # 每行只显示一个启动器，保留完整的路径与说明。
    $lparts = @()
    if ($State.HasPrism) {
        $tag = if ($State.PrismIsPortable) { '便携版' } else { '已有' }
        $lparts += "Prism ($tag @ $($State.PrismDataDir))"
    }
    if ($State.HasMs) { $lparts += '官方启动器' }
    if ($lparts.Count -eq 0) { $lparts += "$($script:C_YELLOW)未检测到$($script:C_RESET)" }
    $firstLine = $true
    foreach ($l in $lparts) {
        if ($firstLine) {
            Write-Host "$(_fmtKey '启动器')$l"
            $firstLine = $false
        } else {
            Write-Host "$CONT$l"
        }
    }

    # 分别报告各启动器的加载器。检测到多个加载器时标记为不明确。
    $loaderParts = @()
    if ($State.HasPrism) {
        $label = if ($State.PrismLoader) { $State.PrismLoader } else { '未安装' }
        $loaderParts += "Prism: $label"
    }
    if ($State.HasMs) {
        $ready = @()
        $incomplete = $false
        foreach ($provider in $script:LOADER_CATALOG.Values) {
            $loaderState = $State.MsLoaderState[$provider.Id]
            if ($loaderState.Ready) { $ready += $provider.DisplayName }
            if ($loaderState.VersionDir -xor $loaderState.Profile) { $incomplete = $true }
        }
        if ($ready.Count -eq 0 -and $incomplete) { $ready += '配置不完整' }
        if ($ready.Count -eq 0) { $ready += '未安装' }
        $loaderParts += "Microsoft: $($ready -join ' + ')"
    }
    if ($loaderParts.Count -gt 0) {
        Write-Host "$(_fmtKey '加载器')$($loaderParts -join ', ')"
    } else {
        Write-Host "$(_fmtKey '加载器')（未检测到启动器）"
    }

    # 模组状态。
    if ($State.PSObject.Properties['ModPackages']) {
        foreach ($loader in Get-LoaderDisplayNames) {
            $pkgShown = if ($State.ModPackages.ContainsKey($loader)) { $State.ModPackages[$loader] } else { "$($script:C_YELLOW)缺少$($script:C_RESET)" }
            Write-Host "$(_fmtKey "$loader 组件")$pkgShown"
        }
    } else {
        $pkgShown = if ($State.ModPackage) { $State.ModPackage } else { "$($script:C_YELLOW)no component JAR in $(Join-Path $script:SCRIPT_DIR 'components')$($script:C_RESET)" }
        Write-Host "$(_fmtKey '模组组件')$pkgShown"
    }
    if ($State.ModInstalled.Count -eq 0) {
        Write-Host "$(_fmtKey '已安装')$($script:C_DIM)（无）$($script:C_RESET)"
    } else {
        $first = $true
        foreach ($k in $State.ModInstalled.Keys) {
            $label = if ($first) { '已安装' } else { '' }
            $val = $State.ModInstalled[$k]
            $loader = if ($State.PSObject.Properties['ModLoaders']) { $State.ModLoaders[$k] } else { $null }
            $expected = if ($loader -and $State.PSObject.Properties['ModPackages'] -and $State.ModPackages.ContainsKey($loader)) { $State.ModPackages[$loader] } else { $State.ModPackage }
            $match = ($val -eq $expected)
            $badge = if ($match) { "$($script:C_GREEN)[一致]$($script:C_RESET)" } else { "$($script:C_YELLOW)[不同]$($script:C_RESET)" }
            $loaderLabel = if ($loader) { " [$loader]" } else { '' }
            Write-Host "$(_fmtKey $label)$k$loaderLabel : $val  $badge"
            $first = $false
        }
    }

    $pins = @($script:LOADER_CATALOG.Values | ForEach-Object { "$($_.DisplayName) $($_.LoaderVersion)" })
    Write-Host "$(_fmtKey '加载器版本')$($pins -join ', ')"
}

# 安装、升级与修复共用选择启动器的逻辑，升级和修复优先考虑已安装的实例。
function Get-SoleInstalledLauncher {
    <#
      如果只有一个启动器已安装模组，升级和修复默认使用它。无法唯一确定时交给选择步骤。
    #>
    param([hashtable]$ModInstalled)
    $installed = @($ModInstalled.Keys | Where-Object { $_ -in 'Prism', 'Microsoft' })
    if ($installed.Count -eq 1) { return $installed[0] }
    return $null
}

function Get-OtherLauncherLabel {
    # 在菜单和提示中标识本次未选择的启动器。
    param([string]$Launcher)
    if ($Launcher -eq 'Prism') { return '官方启动器' }
    return 'Prism'
}

# 未发现 Prism 时允许手动指定目录。
$script:OWN_PRISM_MENU_ITEM = [pscustomobject]@{ Label = '使用已有的 Prism'; Hint = '手动选择未检测到的目录'; Value = 'OwnPrism' }

function Read-PrismDataDir {
    <#
      询问未能自动检测到的 Prism 数据目录。验证后返回目录，取消时不更改已有状态。
    #>
    Write-Host ''
    Write-Host '  请输入包含 prismlauncher.exe 的目录，或选择包含'
    Write-Host '  prismlauncher.cfg 的 Prism 数据目录。'
    while ($true) {
        Write-Host ''
        Write-Host -NoNewline '  Prism 目录（回车取消）    '
        $entered = "$(Read-Host)".Trim().Trim('"')
        if (-not $entered) { throw 'Cancelled by user.' }
        # 用户输入可能含有非法路径字符，路径检测失败时返回输入界面。
        $folder = $null
        if (Test-Path -LiteralPath $entered -PathType Leaf -ErrorAction SilentlyContinue) {
            $folder = Split-Path -Parent (Resolve-Path -LiteralPath $entered).ProviderPath
        } elseif (Test-Path -LiteralPath $entered -ErrorAction SilentlyContinue) {
            $folder = (Resolve-Path -LiteralPath $entered).ProviderPath
        }
        if ($folder) {
            $cfg = Join-Path $folder 'prismlauncher.cfg'
            if (Test-Path -LiteralPath $cfg) { return Split-Path -Parent $cfg }
            $exe = Join-Path $folder 'prismlauncher.exe'
            if (Test-Path -LiteralPath $exe) { return Get-PrismDataDirForExe -Exe $exe }
        }
        Write-Warn "未找到 prismlauncher.exe 或 prismlauncher.cfg，目录为 $entered"
    }
}

function Select-OwnPrism {
    # 本次操作使用玩家提供的 Prism 数据目录。
    param([pscustomobject]$State)
    $dataDir = Read-PrismDataDir
    $State.HasPrism = $true
    $State.PrismDataDir = $dataDir
    # 部分状态对象没有此属性，需要动态添加。
    $State | Add-Member -NotePropertyName PrismNamed -NotePropertyValue $true -Force
    return 'Prism'
}

function Select-Launcher {
    param(
        [pscustomobject]$State,
        [string]$Preferred,
        [switch]$Unattended,
        # 升级或修复时，如果只有一个启动器已经安装模组，优先选用它。
        [pscustomobject]$DetectedState,
        [switch]$BiasToInstalledLauncher
    )
    if ($Preferred) {
        $lname = $Preferred
        if ($lname -eq 'Microsoft' -and -not $State.HasMs) {
            throw '未检测到官方启动器。请安装并启动一次 https://www.minecraft.net/zh-hans/download'
        }
        return $lname
    }
    if ($State.HasPrism -and -not $State.HasMs) { return 'Prism' }
    # 仅开启相应选项时才自动选择唯一已安装的启动器。
    if ($BiasToInstalledLauncher -and $DetectedState -and $DetectedState.ModInstalled) {
        $kept = Get-SoleInstalledLauncher -ModInstalled $DetectedState.ModInstalled
        if ($kept) {
            Write-Trace "Auto-selecting launcher '$kept': sole launcher with an existing install."
            Write-Info "沿用已安装模组的启动器。如需切换到 $(Get-OtherLauncherLabel -Launcher $kept)，请在主菜单选择「安装」。"
            return $kept
        }
    }
    if ($State.HasMs    -and -not $State.HasPrism) {
        # 仅检测到官方启动器时，也向交互用户提供安装 Prism 的选项。
        if ($Unattended) { return 'Microsoft' }
        $choice = Invoke-Menu -Title '  已检测到官方启动器，也可安装 Prism 便携版' -Items @(
            [pscustomobject]@{ Label = '使用官方启动器';  Hint = '使用已有配置或创建新配置';                          Value = 'Microsoft' }
            [pscustomobject]@{ Label = '安装 Prism 便携版';  Hint = "自动下载并创建独立实例"; Value = 'Prism' }
            $script:OWN_PRISM_MENU_ITEM
        )
        if (-not $choice) { throw 'Cancelled by user.' }
        if ($choice -eq 'OwnPrism') { return (Select-OwnPrism -State $State) }
        return $choice
    }
    if ($State.HasPrism -and $State.HasMs) {
        if ($Unattended) {
            # 无人值守模式不能自行在多个启动器间作选择。
            throw 'Both Prism and Microsoft launchers are present. -Launcher is required in -Unattended mode.'
        }
        $choice = Invoke-Menu -Title '  检测到两个启动器，请选择安装位置' -Selected Microsoft -Items @(
            [pscustomobject]@{ Label = 'Prism Launcher';     Hint = '使用独立实例'; Value = 'Prism' }
            [pscustomobject]@{ Label = 'Minecraft 官方启动器'; Hint = '选择 Java 版安装配置';   Value = 'Microsoft' }
        )
        if (-not $choice) { throw 'Cancelled by user.' }
        return $choice
    }
    if ($Unattended) { return 'Prism' }  # 都未检测到时安装便携版 Prism
    $choice = Invoke-Menu -Title '  尚未检测到启动器，请选择操作' -Items @(
        [pscustomobject]@{ Label = '安装 Prism 便携版'; Hint = '推荐'; Value = 'Prism' }
        [pscustomobject]@{ Label = '使用官方启动器';  Hint = '需先安装并运行一次'; Value = 'Microsoft' }
        $script:OWN_PRISM_MENU_ITEM
    )
    if (-not $choice) { throw 'Cancelled by user.' }
    if ($choice -eq 'Microsoft') {
        throw '请安装并运行一次官方启动器 https://www.minecraft.net/zh-hans/download'
    }
    if ($choice -eq 'OwnPrism') { return (Select-OwnPrism -State $State) }
    return 'Prism'
}

function Select-LauncherForUninstall {
    <#
      卸载允许同时选择两个已安装模组的启动器，其他操作只针对一个启动器。
    #>
    param([pscustomobject]$State, [string]$Preferred, [switch]$Unattended)
    if ($Preferred) {
        return $Preferred  # 即使另一边已安装模组，也优先采用显式指定的启动器
    }
    $prismHasMod = $State.ModInstalled.ContainsKey('Prism')
    $msHasMod    = $State.ModInstalled.ContainsKey('Microsoft')
    if ($prismHasMod -and -not $msHasMod) { return 'Prism' }
    if ($msHasMod    -and -not $prismHasMod) { return 'Microsoft' }
    if (-not $prismHasMod -and -not $msHasMod) {
        # 回到标准选择流程，由它统一处理未找到启动器的情形。
        return (Select-Launcher -State $State -Preferred $Preferred -Unattended:$Unattended)
    }
    if ($Unattended) {
        throw 'Both Prism and Microsoft launchers have RTX Remix installed. -Launcher (or pass Both) is required in -Unattended mode.'
    }
    $choice = Invoke-Menu -Title '  两个启动器都已安装 RTX Remix。请选择卸载目标' -Items @(
        [pscustomobject]@{ Label = '仅 Prism';      Hint = "从 Prism 实例中移除";       Value = 'Prism' }
        [pscustomobject]@{ Label = '仅官方启动器';  Hint = '从所选配置的游戏目录移除';    Value = 'Microsoft' }
        [pscustomobject]@{ Label = '两个启动器';  Hint = '同时移除两份 RTX Remix';  Value = 'Both' }
    )
    if (-not $choice) { throw 'Cancelled by user.' }
    return $choice
}

function Get-InstallItemPresets {
    <#
      按当前安装、升级或修复操作确定默认勾选的组件。
    #>
    param([switch]$Unattended, [string]$ModChoice, [string]$ArtPackChoice, [string]$WorldChoice)
    if ($Unattended) {
        return [pscustomobject]@{ Mod = $ModChoice -ne 'Skip'; ArtPack = $ArtPackChoice -eq 'Install'; World = $WorldChoice -eq 'Install' }
    }
    return [pscustomobject]@{ Mod = $ModChoice -ne 'Skip'; ArtPack = $ArtPackChoice -ne 'Skip'; World = $WorldChoice -ne 'Skip' }
}

function Get-InstallStepCount {
    # 基础步骤为检查环境和选择启动器。安装模组还需要选择加载器、校验 Java、配置启动器并写入模组。
    param([pscustomobject]$Items)
    $count = 2
    if ($Items.Mod) { $count += 4 }
    if ($Items.ArtPack) { $count++ }
    if ($Items.World) { $count++ }
    return $count
}

function Select-InstallItems {
    <#
      显示模组、高清材质和展示世界的可选列表，只安装用户勾选的内容。
    #>
    param(
        [ValidateSet('Prism', 'Microsoft')] [string]$Launcher,
        [switch]$Unattended,
        [string]$ModLoader,
        [string]$ModChoice,
        [string]$ArtPackChoice,
        [string]$WorldChoice
    )
    $ticked = Get-InstallItemPresets -Unattended:$Unattended -ModChoice $ModChoice -ArtPackChoice $ArtPackChoice -WorldChoice $WorldChoice
    if ($Unattended) { return $ticked }
    $entries = @(
        [pscustomobject]@{ Value = 'Mod';     Label = 'RTX Remix Renderer';       Hint = '渲染模组';        Find = {
            if ($ModLoader) {
                Get-DistModJar -ModLoader $ModLoader
            } else {
                @(Get-LoaderDisplayNames | ForEach-Object { Get-DistModJar -ModLoader $_ }) |
                    Where-Object { $_ } | Select-Object -First 1
            }
        } }
        [pscustomobject]@{ Value = 'ArtPack'; Label = 'RTX Remix Materials';      Hint = '材质包';   Find = { Get-DistArtPack } }
        [pscustomobject]@{ Value = 'World';   Label = 'RTX Remix Showcase World'; Hint = '展示世界'; Find = { Get-DistWorld } }
    )
    # 多个官方启动器配置可共用游戏目录。
    if ($Launcher -eq 'Microsoft') { $entries[1].Hint += '，影响共用游戏目录的其他配置' }
    foreach ($entry in $entries) {
        # 同类文件有多个时仍展示选项，由对应步骤报告冲突。
        $carried = try { [bool](& $entry.Find) } catch { $true }
        $entry | Add-Member -NotePropertyName Carried -NotePropertyValue $carried
        if (-not $carried) { $ticked.($entry.Value) = $false }
    }
    $selected = 'Continue'
    while ($true) {
        $menuItems = @(foreach ($entry in $entries) {
            $box = if ($ticked.($entry.Value)) { '[x]' } else { '[ ]' }
            $hint = if ($entry.Carried) { $entry.Hint } else { '本安装包未包含' }
            [pscustomobject]@{ Label = "$box $($entry.Label)"; Hint = $hint; Value = $entry.Value; Disabled = -not $entry.Carried }
        })
        $anyTicked = $ticked.Mod -or $ticked.ArtPack -or $ticked.World
        $menuItems += [pscustomobject]@{ Label = '继续'; Hint = '安装已勾选的项目'; Value = 'Continue'; Disabled = -not $anyTicked }
        $choice = Invoke-Menu -Title '  请选择安装内容，按回车勾选或取消勾选' -Items $menuItems -Selected $selected
        if (-not $choice) { throw 'Cancelled by user.' }
        if ($choice -eq 'Continue') { return $ticked }
        $ticked.$choice = -not $ticked.$choice
        $selected = $choice
    }
}

function Select-ModLoader {
    param(
        [string]$Preferred,
        [switch]$Unattended,
        [string]$Mode,
        [string]$Launcher,
        [pscustomobject]$DetectedState
    )
    if ($Preferred) { return $Preferred }
    if ($Unattended) {
        throw "-ModLoader is required in -Unattended mode. Supported loaders: $((Get-LoaderDisplayNames) -join '|')."
    }
    if ($Mode -in @('Upgrade','Repair','Uninstall','Export') -and $DetectedState -and
        $DetectedState.PSObject.Properties['ModLoaders']) {
        $installed = $DetectedState.ModLoaders[$Launcher]
        if (Test-LoaderName $installed) {
            Write-Info "沿用当前加载器 $installed。若要切换加载器，请在主菜单选择「安装」。"
            return $installed
        }
    }
    $items = @(foreach ($provider in $script:LOADER_CATALOG.Values) {
        $hint = "$($provider.DisplayName) $($provider.LoaderVersion)"
        [pscustomobject]@{ Label = $provider.DisplayName; Hint = $hint; Value = $provider.DisplayName }
    })
    $defaultLoader = $script:LOADER_CATALOG[$script:DEFAULT_LOADER_ID].DisplayName
    $choice = Invoke-Menu -Title '  请选择模组加载器' -Items $items -Selected $defaultLoader
    if (-not $choice) { throw 'Cancelled by user.' }
    return $choice
}

function Install-PrismPortable {
    # 选择同架构便携包，验证 SHA-256。指定 PrismVersion 后可直接使用固定版本。
    $pattern = if (Test-HostIsArm64) { 'MSVC-arm64-Portable' } else { 'MSVC-Portable' }
    $zip = New-SessionTempPath 'PrismLauncher-Portable.zip'

    # 排除 Windows MSVC 便携版已知损坏的 Prism 9.0。
    if ($PrismVersion -ne 'latest' -and $PrismVersion -eq '9.0') {
        throw "Prism Launcher 9.0's Windows MSVC portable is broken per the upstream release notes. Use -PrismVersion $($script:PRISM_MIN_PORTABLE_VERSION) or newer."
    }

    $targetAssetName = $null
    $downloadUrl     = $null
    $checksumUrl     = $null
    $expectedSha     = $null
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

    if ($PrismVersion -eq 'latest') {
        # 依次使用 GitHub API、订阅源和固定后备版本。
        $resolvedTag = $null
        $resolvedAsset = $null

        # 首选 GitHub REST API，支持可选的身份验证。
        Write-Info "正在查询 Prism Launcher 最新版本（$pattern）。"
        try {
            $release = Invoke-RestMethod 'https://api.github.com/repos/PrismLauncher/PrismLauncher/releases/latest' `
                -UseBasicParsing -Headers (Get-GitHubHeaders) -ErrorAction Stop
            $resolvedTag = $release.tag_name
            $regex = "^PrismLauncher-Windows-$([regex]::Escape($pattern))-[\d.]+\.zip$"
            $resolvedAsset = $release.assets | Where-Object { $_.name -match $regex } | Select-Object -First 1
            if ($resolvedAsset) {
                $targetAssetName = $resolvedAsset.name
                $downloadUrl     = $resolvedAsset.browser_download_url
                if ($resolvedAsset.PSObject.Properties['digest'] -and $resolvedAsset.digest -match '^sha256:([0-9a-fA-F]{64})$') {
                    $expectedSha = $Matches[1]
                } else {
                    $sumAsset = $release.assets | Where-Object { $_.name -eq "$targetAssetName.sha256" } | Select-Object -First 1
                    if ($sumAsset) { $checksumUrl = $sumAsset.browser_download_url }
                }
            }
        } catch {
            $status = $null
            if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
            $errMsg = $_.Exception.Message
            $authed = [bool]((Get-GitHubHeaders).Authorization)
            if ($status -eq 403 -and -not $authed) {
                Write-Warn "GitHub REST API rate-limited (HTTP 403); falling back to releases atom feed. (Set GITHUB_TOKEN or pass -GitHubToken to authenticate and avoid the anon 60/hr cap.)"
            } else {
                Write-Warn "GitHub REST API lookup failed ($errMsg); falling back to releases atom feed."
            }
        }

        # 其次解析 Atom 订阅源中的标签，该接口不占用 REST API 限额。
        if (-not $resolvedTag -or -not $resolvedAsset) {
            try {
                $feed = Invoke-WebRequest 'https://github.com/PrismLauncher/PrismLauncher/releases.atom' `
                    -UseBasicParsing -Headers @{ 'User-Agent' = 'RtxRemixMinecraft-Installer' } -ErrorAction Stop
                $feedContent = $feed.Content
                if ($feedContent -is [byte[]]) { $feedContent = [System.Text.Encoding]::UTF8.GetString($feedContent) }
                if ($feedContent -match '(?s)<entry>.*?<id>tag:github\.com,2008:Repository/\d+/([^<]+)</id>') {
                    $resolvedTag = $Matches[1].Trim()
                    Write-Info "Atom feed resolved Prism latest tag as '$resolvedTag'."
                } else {
                    Write-Warn "Atom feed returned but no <entry>/<id> parseable."
                }
            } catch {
                Write-Warn "Atom feed fallback failed: $($_.Exception.Message)"
            }
        }

        # 最后使用代码中已验证的后备版本。
        if (-not $resolvedTag) {
            Write-Warn "Falling back to pinned PRISM_FALLBACK_VERSION $($script:PRISM_FALLBACK_VERSION). Install will proceed but may not be strictly latest."
            $resolvedTag = $script:PRISM_FALLBACK_VERSION
        }

        # 只有标签时，根据官方发行资产命名规则构建下载地址。
        if (-not $downloadUrl) {
            $targetAssetName = "PrismLauncher-Windows-$pattern-$resolvedTag.zip"
            $downloadUrl     = "https://github.com/PrismLauncher/PrismLauncher/releases/download/$resolvedTag/$targetAssetName"
            $checksumUrl     = "$downloadUrl.sha256"
        }

        # 即使通过自动检测得到 9.0 也必须拒绝。
        if ($resolvedTag -eq '9.0') {
            throw "Latest resolved to Prism 9.0, which is broken on Windows MSVC portable per upstream. Pin -PrismVersion $($script:PRISM_MIN_PORTABLE_VERSION) or newer."
        }

        # 缺少远端摘要时尝试本地记录的已知校验值。
        if (-not $expectedSha) {
            $knownKey = "$resolvedTag|$pattern"
            if ($script:PRISM_KNOWN_HASHES.ContainsKey($knownKey)) {
                $expectedSha = $script:PRISM_KNOWN_HASHES[$knownKey]
                Write-Info "将校验 Prism $resolvedTag/$pattern 的 SHA-256 摘要。"
            }
        }
    } else {
        # 已指定版本，可直接构造下载地址，不消耗 API 限额。
        $targetAssetName = "PrismLauncher-Windows-$pattern-$PrismVersion.zip"
        $downloadUrl = "https://github.com/PrismLauncher/PrismLauncher/releases/download/$PrismVersion/$targetAssetName"
        $checksumUrl = "$downloadUrl.sha256"
        # 优先使用固定的已知摘要，避免因校验文件下载失败而中断。
        $knownKey = "$PrismVersion|$pattern"
        if ($script:PRISM_KNOWN_HASHES.ContainsKey($knownKey)) {
            $expectedSha = $script:PRISM_KNOWN_HASHES[$knownKey]
            Write-Info "将校验 Prism $PrismVersion/$pattern 的 SHA-256 摘要。"
        }
    }

    Write-Info "正在下载 $targetAssetName。"
    try {
        Invoke-VerifiedDownload -Url $downloadUrl -Destination $zip -ExpectedSha256 $expectedSha -ChecksumUrl $checksumUrl
    } catch {
        # 向指定过早版本的 ARM64 用户说明该版本缺少相应发行包。
        if ((Test-HostIsArm64) -and $_.Exception.Message -match 'HTTP 404|not found') {
            throw "Prism ARM64 portable not available for the pinned version '$PrismVersion'. ARM64 portable builds shipped starting around Prism 7.x. Use -PrismVersion $($script:PRISM_MIN_PORTABLE_VERSION) or newer. Underlying error: $($_.Exception.Message)"
        }
        throw
    }

    if (-not (Test-Path -LiteralPath $script:PRISM_PORTABLE_DIR)) {
        New-Item -ItemType Directory -Path $script:PRISM_PORTABLE_DIR -Force | Out-Null
    }
    try {
        Expand-Archive -LiteralPath $zip -DestinationPath $script:PRISM_PORTABLE_DIR -Force -ErrorAction Stop
    } catch {
        throw "Prism extraction failed: $($_.Exception.Message)"
    }
    if (-not (Test-Path -LiteralPath (Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe'))) {
        throw "Prism install incomplete: $(Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe') is missing after extract."
    }
    Disable-PrismUpdateCheck -PortableDir $script:PRISM_PORTABLE_DIR
    Write-Info "已将 Prism Launcher 安装到 $($script:PRISM_PORTABLE_DIR)"
}

function Disable-PrismUpdateCheck {
    <#
      预先设置便携版的 prismlauncher.cfg，关闭自动检测与下载更新。保留现有的用户设置。
    #>
    param([Parameter(Mandatory)] [string]$PortableDir)
    $cfg = Join-Path $PortableDir 'prismlauncher.cfg'
    if (Test-Path -LiteralPath $cfg) {
        Write-Trace "prismlauncher.cfg already exists, skipping update-check disable (respecting user prefs)."
        return
    }
    $lines = @(
        '[General]'
        # 关闭定时查询 GitHub 更新的功能。
        'AutoCheckUpdates=false'
        # 即使发现更新也不自动下载。
        'AutoUpdate=false'
    )
    try {
        ($lines -join "`r`n") + "`r`n" | Set-Content -LiteralPath $cfg -Encoding ascii -NoNewline
        Write-Info '已关闭向导管理的 Prism 便携版自动更新检查。'
    } catch {
        # 此项失败不影响安装，用户可在 Prism 中手动关闭。
        Write-Warn "Could not write prismlauncher.cfg (non-fatal): $($_.Exception.Message)"
    }
}

function Initialize-PrismInstance {
    param([string]$InstanceDir, [Parameter(Mandatory)] [string]$ModLoader)
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $cfg = Join-Path $InstanceDir 'instance.cfg'
    if (Test-Path -LiteralPath $cfg) {
        Write-Info "使用现有 Prism 实例    $($script:PRISM_INSTANCE_NAME)"
    } else {
        Write-Info "新建 Prism 实例    $($script:PRISM_INSTANCE_NAME)"
        New-Item -ItemType Directory -Path (Join-Path $InstanceDir '.minecraft') -Force | Out-Null
        @(
            'InstanceType=OneSix'
            "name=$($script:PRISM_INSTANCE_NAME)"
            "JavaVersion=$($script:JAVA_TARGET)"
        ) -join "`r`n" | Out-File -LiteralPath $cfg -Encoding ascii -NoNewline
    }

    $packPath = Join-Path $InstanceDir 'mmc-pack.json'
    $components = @()
    if (Test-Path -LiteralPath $packPath -PathType Leaf) {
        try {
            $existing = [IO.File]::ReadAllText($packPath, [Text.UTF8Encoding]::new($false)) | ConvertFrom-Json -ErrorAction Stop
            $loaderUids = @($script:LOADER_CATALOG.Values | ForEach-Object PrismUid)
            $components = @($existing.components | Where-Object {
                $_.uid -ne 'net.minecraft' -and $_.uid -notin $loaderUids
            })
        } catch {
            throw "Cannot safely switch the Prism loader because mmc-pack.json is invalid: $($_.Exception.Message)"
        }
    }
    $loaderComponent = @{
        cachedName = $provider.PrismCachedName
        uid = $provider.PrismUid
        version = $provider.LoaderVersion
    }
    $pack = [ordered]@{
        components = @(@{ cachedName = 'Minecraft'; important = $true; uid = 'net.minecraft'; version = $script:MC_VERSION }) +
            @($loaderComponent) + @($components)
        formatVersion = 1
    }
    Write-FileAtomic -Path $packPath -Content ($pack | ConvertTo-Json -Depth 8) -Backup
    Write-Info "Prism 实例已配置为 $ModLoader。"
}

function Set-PrismJavaPin {
    param([string]$InstanceCfg, [string]$JavaExe)
    if (-not (Test-Path -LiteralPath $InstanceCfg)) { return }
    $javaw = if ($JavaExe) {
        Join-Path (Split-Path -Parent $JavaExe) 'javaw.exe'
    } else {
        Join-Path $script:MANAGED_JDK_DIR 'bin\javaw.exe'
    }
    if (-not (Test-Path -LiteralPath $javaw -PathType Leaf)) { return }
    # 已按发行目录核实主版本和架构，仅覆盖这个实例的原版 Java 限制。
    Set-PrismCfgValues -Cfg $InstanceCfg -Values ([ordered]@{
        OverrideJavaLocation    = 'true'
        AutomaticJava           = 'false'
        IgnoreJavaCompatibility = 'true'
        JavaVersion             = "$($script:JAVA_TARGET)"
        JavaPath             = $javaw -replace '\\', '/'
    })
    Write-Info "Prism 实例已使用 Java $($script:JAVA_TARGET)（$javaw）。"
}

# 官方启动器配置采用原子写入。
function Write-FileAtomic {
    <#
      先在同一目录写入临时文件，完成后再原子替换目标文件，防止留下只写入一部分的启动器配置。
    #>
    param(
        [Parameter(Mandatory)] [string]$Path,
        [Parameter(Mandatory)] [string]$Content,
        [switch]$Bom,
        [switch]$Backup
    )
    $encoding = [System.Text.UTF8Encoding]::new($Bom.IsPresent)
    $dir = Split-Path -Parent $Path
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    $tmp = "$Path.tmp-$([guid]::NewGuid().ToString('N').Substring(0,8))"
    try {
        [System.IO.File]::WriteAllText($tmp, $Content, $encoding)
        if ($Backup -and (Test-Path -LiteralPath $Path)) {
            [IO.File]::Replace($tmp, $Path, "$Path.bak")
        } else {
            Move-Item -LiteralPath $tmp -Destination $Path -Force -ErrorAction Stop
        }
    } finally {
        if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
    }
}

function New-FileSnapshot {
    param([Parameter(Mandatory)] [string]$Path)
    $exists = Test-Path -LiteralPath $Path -PathType Leaf
    return [pscustomobject]@{
        Path    = $Path
        Existed = $exists
        Bytes   = if ($exists) { [IO.File]::ReadAllBytes($Path) } else { $null }
    }
}

function Restore-FileSnapshot {
    param([Parameter(Mandatory)] [pscustomobject]$Snapshot)
    if ($Snapshot.Existed) {
        $parent = Split-Path -Parent $Snapshot.Path
        if (-not (Test-Path -LiteralPath $parent)) {
            New-Item -ItemType Directory -Path $parent -Force | Out-Null
        }
        $tmp = "$($Snapshot.Path).restore-$([guid]::NewGuid().ToString('N'))"
        try {
            [IO.File]::WriteAllBytes($tmp, [byte[]]$Snapshot.Bytes)
            Move-Item -LiteralPath $tmp -Destination $Snapshot.Path -Force -ErrorAction Stop
        } finally {
            if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Force }
        }
    } elseif (Test-Path -LiteralPath $Snapshot.Path) {
        Remove-Item -LiteralPath $Snapshot.Path -Force
    }
}

function Sync-JvmArgs {
    <#
      比较当前值、上次推荐值与本次推荐值。升级旧版默认参数，同时保留玩家自行调整的参数。
    #>
    param(
        [ValidateSet('Prism','Microsoft')] [string]$For,
        [string]$PrismCfg,
        [string]$ModLoader,
        [switch]$Unattended
    )
    if ($For -eq 'Prism') {
        if (-not (Test-Path -LiteralPath $PrismCfg)) { return }
        # Prism 重写配置后可能在 JvmArgs 两端添加双引号，比较前先移除。
        $current = [string](Get-PrismCfgValue -Text (Read-PrismCfg -Cfg $PrismCfg) -Key 'JvmArgs')
        if ($current.Length -ge 2 -and $current.StartsWith('"') -and $current.EndsWith('"')) {
            $current = $current.Substring(1, $current.Length - 2).Trim()
        }
        $record = Read-PrismInstallerRecord -Cfg $PrismCfg
        $recommended = Get-PrismJvmArgs -JvmArgs $script:RECOMMENDED_JVM_ARGS
        if ($current -eq $recommended) {
            Write-Info 'Prism 实例的 JVM 参数已与启动器默认值一致，保留当前设置。'
            Sync-PrismMemory -Cfg $PrismCfg -Record $record
            return
        }
        if ($current -eq '') {
            Write-Info '已将推荐的 JVM 参数应用到 Prism 实例。'
            Write-PrismJvmArgs -Cfg $PrismCfg
            Sync-PrismMemory -Cfg $PrismCfg -Record $record
            return
        }
        if (Test-InstallerJvmArgs -JvmArgs $current -For Prism -Record $record) {
            $refused = @(Get-PrismRefusedJvmArgs -JvmArgs $current)
            $reason = if ($refused.Count -gt 0) { " Prism refuses to launch with their $($refused -join ' ')." } else { '' }
            Write-Info "Replacing the JVM args an earlier installer wrote to the Prism instance with launcher defaults.$reason"
            Backup-PrismCfg -Cfg $PrismCfg
            Write-Info "Previous JVM args, kept in instance.cfg.bak: $current"
            Write-PrismJvmArgs -Cfg $PrismCfg
            Sync-PrismMemory -Cfg $PrismCfg -Record $record -BackedUp
            return
        }
        $refusal = Get-PrismJvmArgsRefusal -JvmArgs $current
        if ($Unattended) {
            if ($refusal) {
                Write-Warn "Prism instance JVM args differ; keeping existing (unattended). $refusal Change them in the instance's Java settings in Prism, or run the installer without -Unattended to replace them."
            } else {
                Write-Info 'Prism instance JVM args differ; keeping existing (unattended).'
            }
            return
        }
        $heapMiB = (Get-PrismMemorySettings -JvmArgs $script:RECOMMENDED_JVM_ARGS)['MaxMemAlloc']
        $notes = @(
            $refusal
            if ($heapMiB) { "替换参数也会将 Prism 实例的最大内存设为 $heapMiB MiB。" }
        )
        if (Confirm-JvmArgsOverwrite -Label 'Prism 实例' -Current $current -Recommended $recommended -Note $notes) {
            Write-PrismJvmArgs -Cfg $PrismCfg
            Write-Info '已将 Prism 实例的 JVM 参数更新为启动器默认值。'
            Write-PrismMemory -Cfg $PrismCfg
        } elseif ($refusal) {
            Write-Warn "Keeping existing Prism JVM args. $refusal Change them in the instance's Java settings in Prism."
        } else {
            Write-Info 'Keeping existing Prism JVM args.'
        }
        return
    }

    $lp = Get-MsLauncherProfilesPath
    $json = Read-MsProfiles -Path $lp
    $key = Get-MsProfileKey -ModLoader $ModLoader -Profiles $json.profiles
    if ($json.profiles.PSObject.Properties[$key] -and
        (Update-MsJvmArgs -Profile $json.profiles.$key -Unattended:$Unattended)) {
        Write-FileAtomic -Path $lp -Content ($json | ConvertTo-Json -Depth 100) -Backup
    }
}

function Update-MsJvmArgs {
    param([pscustomobject]$Profile, [switch]$Unattended)
    # 26.4.1 根据系统和可用内存选择回收器与堆大小。保留已有参数，未设置时交给官方启动器。
    if ($script:KEEP_LAUNCHER_JVM) {
        Write-Info '保留当前配置的 JVM 参数。未指定参数时使用官方启动器提供的默认值。'
        return $false
    }
    $current = $Profile.javaArgs
    if ($current -eq $script:RECOMMENDED_JVM_ARGS) {
        Write-Info '官方启动器的 JVM 参数已与推荐值一致。'
        return $false
    }
    if ($current) {
        if (Test-InstallerJvmArgs -JvmArgs $current -For Microsoft) {
            Write-Info "旧版安装器设置的 JVM 参数将在配置备份中保留。原参数为 $current"
        } elseif ($Unattended) {
            Write-Info '无人值守模式保留自定义 JVM 参数。'
            return $false
        } elseif (-not (Confirm-JvmArgsOverwrite -Label '官方启动器' -Current $current -Recommended $script:RECOMMENDED_JVM_ARGS)) {
            return $false
        }
    }
    $Profile | Add-Member -NotePropertyName javaArgs -NotePropertyValue $script:RECOMMENDED_JVM_ARGS -Force
    return $true
}

function Get-InstallerJvmArgsSets {
    # 所有曾发布的推荐参数从旧到新排列，最后一项为当前推荐值。
    return @($script:PREVIOUS_RECOMMENDED_JVM_ARGS) + @($script:RECOMMENDED_JVM_ARGS)
}

function Test-InstallerJvmArgs {
    <#
      检查启动参数是否完整匹配某一版安装器写入的推荐值，兼容 Prism 的参数格式。
    #>
    param(
        [string]$JvmArgs,
        [ValidateSet('Prism','Microsoft')] [string]$For,
        [System.Collections.IDictionary]$Record
    )
    if ($For -eq 'Prism' -and $Record -and $Record.Contains('JvmArgs') -and $JvmArgs -eq $Record['JvmArgs']) {
        return $true
    }
    foreach ($set in Get-InstallerJvmArgsSets) {
        if ($JvmArgs -eq $set) { return $true }
        if ($For -eq 'Prism' -and $JvmArgs -eq (Get-PrismJvmArgs -JvmArgs $set)) { return $true }
    }
    return $false
}

function Test-PrismMemoryRecorded {
    # 比对实例内存与上次安装记录，判断玩家是否手动修改。
    param([string]$Text, [System.Collections.IDictionary]$Record)
    foreach ($key in 'OverrideMemory', 'MinMemAlloc', 'MaxMemAlloc') {
        if (-not ($Record -and $Record.Contains($key))) { return $false }
        if ((Get-PrismCfgValue -Text $Text -Key $key) -ne $Record[$key]) { return $false }
    }
    return $true
}

function Get-PrismInstallerRecordPath {
    param([string]$Cfg)
    return Join-Path (Split-Path -Parent $Cfg) $script:PRISM_INSTALLER_RECORD
}

function Read-PrismInstallerRecord {
    <#
      读取 instance.cfg 旁的安装记录。记录缺失或无法解析时不推断配置归属。
    #>
    param([string]$Cfg, [switch]$Quiet)
    $record = @{}
    $path = Get-PrismInstallerRecordPath -Cfg $Cfg
    if (-not (Test-Path -LiteralPath $path)) { return $record }
    $problem = $null
    try {
        $json = [System.IO.File]::ReadAllText($path, [System.Text.UTF8Encoding]::new($false)) | ConvertFrom-Json -ErrorAction Stop
        if ($json -isnot [System.Management.Automation.PSCustomObject]) { $problem = 'it holds no JSON object' }
    } catch {
        $problem = $_.Exception.Message
    }
    if (-not $problem) {
        $version = $json.PSObject.Properties['formatVersion']
        if (-not ($version -and ($version.Value -is [int] -or $version.Value -is [long]) -and $version.Value -eq 1)) {
            $problem = 'its formatVersion is not 1'
        }
    }
    if (-not $problem) {
        foreach ($key in $script:PRISM_INSTALLER_RECORD_KEYS) {
            $property = $json.PSObject.Properties[$key]
            if (-not $property) { continue }
            if ($property.Value -isnot [string]) { $problem = "its $key is not a string"; break }
            $record[$key] = $property.Value
        }
    }
    if ($problem) {
        if (-not $Quiet) {
            Write-Warn "Could not read $($script:PRISM_INSTALLER_RECORD) beside the Prism instance's instance.cfg ($problem); memory set on the instance counts as yours."
        }
        return @{}
    }
    return $record
}

function Write-PrismInstallerRecord {
    # 记下本次写入实例的参数，保留记录中未更新的字段。
    param([string]$Cfg, [System.Collections.IDictionary]$Values)
    $record = Read-PrismInstallerRecord -Cfg $Cfg -Quiet
    foreach ($key in $Values.Keys) { $record[$key] = [string]$Values[$key] }
    $ordered = [ordered]@{ formatVersion = 1 }
    foreach ($key in $script:PRISM_INSTALLER_RECORD_KEYS) {
        if ($record.Contains($key)) { $ordered[$key] = $record[$key] }
    }
    Write-FileAtomic -Path (Get-PrismInstallerRecordPath -Cfg $Cfg) -Content (ConvertTo-Json -InputObject $ordered)
}

function Backup-PrismCfg {
    # 自动替换实例配置前，将旧版备份到 instance.cfg.bak。
    param([string]$Cfg)
    Copy-Item -LiteralPath $Cfg -Destination "$Cfg.bak" -Force
}

function Write-PrismJvmArgs {
    param([string]$Cfg)
    $jvmArgs = Get-PrismJvmArgs -JvmArgs $script:RECOMMENDED_JVM_ARGS
    Set-PrismCfgValues -Cfg $Cfg -Values ([ordered]@{
        OverrideJavaArgs = 'true'
        JvmArgs          = $jvmArgs
    })
    Write-PrismInstallerRecord -Cfg $Cfg -Values @{ JvmArgs = $jvmArgs }
}

function Get-PrismJvmArgs {
    <#
      按原顺序移除 JVM 堆参数。Prism 需要将堆大小单独写入实例的内存字段。
    #>
    param([string]$JvmArgs)
    $heapOptions = $script:MAX_HEAP_OPTIONS + $script:MIN_HEAP_OPTIONS
    $kept = @(-split $JvmArgs | Where-Object {
        $argument = $_
        -not ($heapOptions | Where-Object { $argument.StartsWith($_, [StringComparison]::Ordinal) })
    })
    return $kept -join ' '
}

function Get-PrismRefusedJvmArgs {
    # 找出会让 Prism 拒绝启动实例的参数，匹配时区分大小写。
    param([string]$JvmArgs)
    return @(-split $JvmArgs | Where-Object { [regex]::IsMatch($_, $script:PRISM_REFUSED_JVM_ARG) })
}

function Get-PrismJvmArgsRefusal {
    # 返回参数冲突说明，无冲突时返回空字符串。
    param([string]$JvmArgs)
    $refused = @(Get-PrismRefusedJvmArgs -JvmArgs $JvmArgs)
    if ($refused.Count -eq 0) { return '' }
    return "Prism refuses to launch the instance while its JVM args hold $($refused -join ' ')."
}

function Sync-PrismMemory {
    <#
      若实例仍使用推荐的启动参数，结合安装记录判断哪些内存字段可以同步更新。
    #>
    param([string]$Cfg, [System.Collections.IDictionary]$Record, [switch]$BackedUp)
    $memory = Get-PrismMemorySettings -JvmArgs $script:RECOMMENDED_JVM_ARGS
    if ($memory.Count -eq 0) { return }
    $text = Read-PrismCfg -Cfg $Cfg
    $differing = @($memory.Keys | Where-Object { (Get-PrismCfgValue -Text $text -Key $_) -ne $memory[$_] })
    if ($differing.Count -eq 0) { Write-Info 'Prism instance memory already matches the recommended heap; no change.'; return }
    if (Test-PrismMemoryRecorded -Text $text -Record $Record) {
        $previous = "minimum $(Get-PrismCfgValue -Text $text -Key 'MinMemAlloc') MiB, maximum $(Get-PrismCfgValue -Text $text -Key 'MaxMemAlloc') MiB"
        if (-not $BackedUp) { Backup-PrismCfg -Cfg $Cfg }
        Write-Info "Replacing the memory the installer set earlier on the Prism instance ($previous, kept in instance.cfg.bak)."
        Write-PrismMemory -Cfg $Cfg
        return
    }
    $override = Get-PrismCfgValue -Text $text -Key 'OverrideMemory'
    if ($override -eq 'true') {
        Write-Info "Keeping the memory set on the Prism instance, which gives the game its heap; the recommended maximum is $($memory.MaxMemAlloc) MiB."
        return
    }
    if ($null -ne $override) {
        Write-Info "Keeping Prism's global memory for the instance, as chosen in Prism. It gives the game its heap; the recommended maximum is $($memory.MaxMemAlloc) MiB."
        return
    }
    Write-PrismMemory -Cfg $Cfg
}

function Write-PrismMemory {
    param([string]$Cfg)
    $memory = Get-PrismMemorySettings -JvmArgs $script:RECOMMENDED_JVM_ARGS
    if ($memory.Count -eq 0) { return }
    Set-PrismCfgValues -Cfg $Cfg -Values $memory
    Write-PrismInstallerRecord -Cfg $Cfg -Values $memory
    Write-Info "Prism 实例的最大堆内存已设为 $($memory.MaxMemAlloc) MiB。"
}

function Get-PrismMemorySettings {
    <#
      从启动参数换算出 Prism 的初始堆、最大堆和覆盖开关，使游戏获得相同的堆设置。
    #>
    param([string]$JvmArgs)
    $maxMiB = Get-HeapMiB -JvmArgs $JvmArgs -Options $script:MAX_HEAP_OPTIONS
    if (-not $maxMiB) { return [ordered]@{} }
    $minMiB = Get-HeapMiB -JvmArgs $JvmArgs -Options $script:MIN_HEAP_OPTIONS
    if ($null -eq $minMiB) { $minMiB = $script:PRISM_MIN_MEM_MIB }
    return [ordered]@{
        OverrideMemory = 'true'
        MinMemAlloc    = [string][math]::Min($minMiB, $maxMiB)
        MaxMemAlloc    = [string]$maxMiB
    }
}

function Get-HeapMiB {
    # 最后出现的堆大小参数生效，向上取整到 MiB。未指定时返回空值。
    param([string]$JvmArgs, [string[]]$Options)
    $arguments = @(-split $JvmArgs)
    [array]::Reverse($arguments)
    foreach ($argument in $arguments) {
        $option = $Options | Where-Object { $argument.StartsWith($_, [StringComparison]::Ordinal) } | Select-Object -First 1
        if (-not $option) { continue }
        $size = [regex]::Match($argument.Substring($option.Length), '^(\d+)([kmgt]?)$', 'IgnoreCase')
        if (-not $size.Success) { throw "$argument is not a heap size the JVM accepts." }
        $unitBytes = @{ '' = 1; 'k' = 1KB; 'm' = 1MB; 'g' = 1GB; 't' = 1TB }[$size.Groups[2].Value]
        return [int64][math]::Ceiling([int64]$size.Groups[1].Value * $unitBytes / 1MB)
    }
    return $null
}

function Read-PrismCfg {
    # Prism 的配置采用无 BOM 的 UTF-8，Windows PowerShell 需要显式指定编码。
    param([string]$Cfg)
    return [System.IO.File]::ReadAllText($Cfg, [System.Text.UTF8Encoding]::new($false))
}

function Get-PrismCfgLines {
    <#
      逐行读取 instance.cfg，保留原换行符，并标识当前行是否属于实例自身的配置区。
    #>
    param([string]$Text)
    $section = 'General'
    foreach ($line in [regex]::Split($Text, '(?<=\n)')) {
        if ($line -eq '') { continue }
        $header = [regex]::Match($line, '^\s*\[([^\]]*)\]\s*$')
        if ($header.Success) { $section = $header.Groups[1].Value }
        [pscustomobject]@{ Text = $line; IsHeader = $header.Success; InGeneral = $section -eq 'General' }
    }
}

function Get-PrismCfgValue {
    # 只读取实例自身的设置，未设置时返回空值。
    param([string]$Text, [string]$Key)
    $pattern = "^\s*$([regex]::Escape($Key))\s*=([^\r\n]*)"
    foreach ($line in @(Get-PrismCfgLines -Text $Text)) {
        if (-not $line.InGeneral) { continue }
        $match = [regex]::Match($line.Text, $pattern, 'IgnoreCase')
        if ($match.Success) { return $match.Groups[1].Value.Trim() }
    }
    return $null
}

function Set-PrismCfgValues {
    <#
      只替换或补充 [General] 区的指定键，保留其余分区、注释和原换行方式。
    #>
    param([string]$Cfg, [System.Collections.IDictionary]$Values)
    $text = Read-PrismCfg -Cfg $Cfg
    $newline = if ($text.Contains("`r`n") -or -not $text.Contains("`n")) { "`r`n" } else { "`n" }
    $lines = [System.Collections.Generic.List[string]]::new()
    $missing = [System.Collections.Generic.List[string]]::new([string[]]@($Values.Keys))
    $insertAt = 0
    foreach ($line in @(Get-PrismCfgLines -Text $text)) {
        $content = $line.Text
        if ($line.InGeneral -and -not $line.IsHeader) {
            foreach ($key in $Values.Keys) {
                if ($content -match "^\s*$([regex]::Escape($key))\s*=") {
                    $content = "$key=$($Values[$key])" + [regex]::Match($line.Text, '\r?\n$').Value
                    [void]$missing.Remove($key)
                }
            }
        }
        $lines.Add($content)
        if ($line.InGeneral -and $content.Trim()) { $insertAt = $lines.Count }
    }
    if ($missing.Count -gt 0) {
        $added = [string[]]@($missing | ForEach-Object { "$_=$($Values[$_])$newline" })
        if ($insertAt -gt 0 -and -not $lines[$insertAt - 1].EndsWith("`n")) {
            # 原文件末行没有换行时，新增末行沿用该格式。
            $lines[$insertAt - 1] += $newline
            $added[-1] = $added[-1].Substring(0, $added[-1].Length - $newline.Length)
        }
        $lines.InsertRange($insertAt, $added)
    }
    Write-FileAtomic -Path $Cfg -Content (-join $lines)
}

function Confirm-JvmArgsOverwrite {
    param([string]$Label, [string]$Current, [string]$Recommended, [string[]]$Note)
    Write-Host ''
    Write-Host "  $($script:ICON_WARN) $($script:C_YELLOW)$Label$($script:C_RESET) 已使用自定义 JVM 参数。"
    Write-Host ''
    Write-Host "     $($script:C_BOLD)当前参数$($script:C_RESET)     $($script:C_DIM)$Current$($script:C_RESET)"
    Write-Host "     $($script:C_BOLD)推荐参数$($script:C_RESET) $($script:C_DIM)$Recommended$($script:C_RESET)"
    Write-Host ''
    Write-Host '  安装器推荐使用 G1GC 和 2 GB 最大堆内存。'
    Write-Host '  替换后，原先的分析选项、测试开关或自定义内存将不再生效。'
    foreach ($line in $Note) { if ($line) { Write-Host "  $line" } }
    return (Confirm-YesNo -Prompt '是否使用默认 JVM 参数替换当前设置？' -DefaultNo)
}

function Initialize-Prism {
    param([pscustomobject]$State, [string]$JavaExe, [switch]$Unattended, [Parameter(Mandatory)] [string]$ModLoader)
    # 直接修改共享的状态对象，使后续步骤使用同一 Prism 数据目录。
    if ($State.PrismDataDir -and $State.PrismDataDir -ne $script:PRISM_PORTABLE_DIR) {
        Write-Info "使用现有的 Prism 数据目录 $($State.PrismDataDir)"
    } elseif (Test-Path -LiteralPath (Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe')) {
        Write-Info "使用现有的 Prism 便携版 $($script:PRISM_PORTABLE_DIR)"
    } else {
        Install-PrismPortable
    }
    if (-not $State.PrismDataDir) { $State.PrismDataDir = $script:PRISM_PORTABLE_DIR }
    $instanceDir = Get-PrismInstanceDir -DataDir $State.PrismDataDir
    Initialize-PrismInstance -InstanceDir $instanceDir -ModLoader $ModLoader
    # 手动指定 Prism 的记录随实例一起保留或移除。
    if ($State.PrismNamed -and (Test-Path -LiteralPath (Join-Path $instanceDir 'instance.cfg'))) {
        Write-FileAtomic -Path $script:PRISM_DATA_DIR_RECORD -Content $State.PrismDataDir
    }
    Write-Info "正在配置 Minecraft $($script:MC_VERSION) 的 JVM 参数。"
    Sync-JvmArgs -For Prism -PrismCfg (Join-Path $instanceDir 'instance.cfg') -Unattended:$Unattended
    Set-PrismJavaPin -InstanceCfg (Join-Path $instanceDir 'instance.cfg') -JavaExe $JavaExe
    return $instanceDir
}

function Initialize-MicrosoftLauncher {
    param(
        [Parameter(Mandatory)] [string]$JavaExe,
        [switch]$Unattended,
        [Parameter(Mandatory)] [string]$ModLoader
    )
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $path = Get-MsLauncherProfilesPath
    $document = Read-MsProfiles -Path $path
    $key = Get-MsProfileKey -ModLoader $ModLoader -Profiles $document.profiles
    $before = $document.profiles.$key
    if ($script:MS_TARGET -and ($before.lastVersionId -ne $script:MS_TARGET.Version -or
        (Get-MsGameDirectory -Profile $before) -ne $script:MS_TARGET.GameDir)) {
        throw '确认后启动器配置发生变化，请退出启动器并重新选择安装目录。'
    }
    $versionFile = Join-Path $env:APPDATA ".minecraft\versions\$($provider.VersionId)\$($provider.VersionId).json"
    if (Test-Path -LiteralPath $versionFile -PathType Leaf) {
        Write-Info "使用已安装的 $($provider.VersionId)。"
    } elseif ($provider.MicrosoftKind -eq 'Installer') {
        Initialize-MicrosoftLoaderInstaller -JavaExe $JavaExe -ModLoader $provider.DisplayName
    } elseif ($provider.MicrosoftKind -eq 'Fabric') {
        Write-Info '正在下载 Fabric Loader 安装程序。'
        $url = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/$($script:FABRIC_INSTALLER_VER)/fabric-installer-$($script:FABRIC_INSTALLER_VER).jar"
        $jar = New-SessionTempPath 'fabric-installer.jar'
        $pinned = if ($script:FABRIC_INSTALLER_SHA256) { $script:FABRIC_INSTALLER_SHA256 } else { $null }
        Invoke-VerifiedDownload -Url $url -Destination $jar -ExpectedSha256 $pinned -ChecksumUrl "$url.sha256"
        # 由本向导统一写入用户选中的配置，避免安装程序自行覆盖经典版配置。
        $fabricOut = & $JavaExe -jar $jar client -noprofile -mcversion $script:MC_VERSION -loader $provider.LoaderVersion 2>&1
        if ($LASTEXITCODE -ne 0) {
            $fabricOut | ForEach-Object { Write-Warn "$_" }
            throw 'Fabric Loader 安装失败。'
        }
    } else {
        throw "官方启动器不支持该加载器 $ModLoader。"
    }
    if (-not (Test-Path -LiteralPath $versionFile -PathType Leaf)) {
        throw "加载器安装后仍缺少版本文件 $versionFile。"
    }
    Ensure-MsLoaderProfile -ModLoader $ModLoader -Document $document -JavaExe $JavaExe -Unattended:$Unattended
}

function Initialize-MicrosoftLoaderInstaller {
    param(
        [Parameter(Mandatory)] [string]$JavaExe,
        [Parameter(Mandatory)] [string]$ModLoader
    )
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    if ($provider.MicrosoftKind -ne 'Installer') {
        throw "Loader '$($provider.DisplayName)' does not use a Microsoft launcher installer."
    }
    $versionDir = Join-Path $env:APPDATA ".minecraft\versions\$($provider.VersionId)"
    Write-Info "正在下载 $($provider.DisplayName) $($provider.LoaderVersion) 安装程序。"
    $releaseVersion = if ($provider.InstallerReleaseIncludesMinecraft) {
        "$($script:MC_VERSION)-$($provider.LoaderVersion)"
    } else {
        $provider.LoaderVersion
    }
    $artifact = "$($provider.InstallerArtifact)-$releaseVersion-installer.jar"
    $url = "$($provider.InstallerRepository)/$($provider.InstallerGroupPath)/$releaseVersion/$artifact"
    $jar = New-SessionTempPath "$($provider.Provider)-installer.jar"
    $pinned = $script:LOADER_INSTALLER_SHA256[$artifact]
    Invoke-VerifiedDownload -Url $url -Destination $jar -ExpectedSha256 $pinned -ChecksumUrl "$url.sha256"
    $mcRoot = Join-Path $env:APPDATA '.minecraft'
    $installerOut = & $JavaExe -jar $jar $provider.InstallerClientArg $mcRoot 2>&1
    if ($LASTEXITCODE -ne 0) {
        $installerOut | ForEach-Object { Write-Warn "$_" }
        throw "$($provider.DisplayName) installer execution failed (non-zero exit)."
    }
    if (-not (Test-Path -LiteralPath $versionDir)) {
        throw "$($provider.DisplayName) installer reported success but did not create $versionDir."
    }
}

function Ensure-MsLoaderProfile {
    param(
        [Parameter(Mandatory)] [string]$ModLoader,
        [pscustomobject]$Document,
        [string]$JavaExe,
        [switch]$Unattended
    )
    $lp = Get-MsLauncherProfilesPath
    if (-not $Document) { $Document = Read-MsProfiles -Path $lp }
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $key = Get-MsProfileKey -ModLoader $provider.DisplayName -Profiles $Document.profiles
    if (-not $Document.profiles.PSObject.Properties[$key]) {
        $time = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ')
        $profile = [pscustomobject][ordered]@{ created = $time; icon = 'Furnace'; lastUsed = $time; type = 'custom' }
        $Document.profiles | Add-Member -NotePropertyName $key -NotePropertyValue $profile
    } else {
        $profile = $Document.profiles.$key
    }
    if ([string]::IsNullOrWhiteSpace($profile.name)) {
        $profile | Add-Member -NotePropertyName name -NotePropertyValue $provider.MicrosoftProfileName -Force
    }
    $profile | Add-Member -NotePropertyName lastVersionId -NotePropertyValue $provider.VersionId -Force
    if ($JavaExe) {
        $javaw = Join-Path (Split-Path -Parent $JavaExe) 'javaw.exe'
        $profile | Add-Member -NotePropertyName javaDir -NotePropertyValue $javaw -Force
    }
    $null = Update-MsJvmArgs -Profile $profile -Unattended:$Unattended
    # 仅提交所选配置的更改。旧 Java、启动参数和其他游戏目录都可从同目录的备份恢复。
    Write-FileAtomic -Path $lp -Content ($Document | ConvertTo-Json -Depth 100) -Backup
    Write-Info "已配置官方启动器中的「$($profile.name)」。"
}

function Test-ModInstallPayload {
    param([Parameter(Mandatory)] [string]$ModLoader)
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    $component = Get-DistModJar -ModLoader $ModLoader
    if (-not $component) {
        throw "No $ModLoader rtx-remix-renderer JAR found in $(Join-Path $script:SCRIPT_DIR $provider.ArtifactDirectory)"
    }
    $runtimeArch = if (Test-HostIsArm64) { 'arm64' } else { 'win64' }
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($component)
    try {
        if ($null -ne $archive.GetEntry("native/remix-sdk-$runtimeArch/d3d9.dll")) { return }
        $bundledRuntimeArches = @(
            $archive.Entries |
                ForEach-Object {
                    if ($_.FullName -match '^native/remix-sdk-([^/]+)/') { $Matches[1] }
                } |
                Sort-Object -Unique
        )
    } finally {
        $archive.Dispose()
    }
    if ($bundledRuntimeArches.Count -ne 0) {
        throw "The selected $ModLoader JAR contains a runtime for $($bundledRuntimeArches -join ', '), but this host requires $runtimeArch."
    }

    $runtimeRoot = Join-Path $script:SCRIPT_DIR 'runtime'
    foreach ($relative in @(
        "native\remix-sdk-$runtimeArch\d3d9.dll",
        "native\remix-sdk-$runtimeArch\remixbridge.dll",
        'native\rtx.conf'
    )) {
        if (-not (Test-Path -LiteralPath (Join-Path $runtimeRoot $relative) -PathType Leaf)) {
            throw "The installer runtime is missing $($relative.Replace('\', '/'))."
        }
    }
    $textures = Join-Path $runtimeRoot 'native\textures'
    if (-not (Test-Path -LiteralPath $textures -PathType Container) -or
        @(Get-ChildItem -LiteralPath $textures -File -Recurse -ErrorAction SilentlyContinue).Count -eq 0) {
        throw 'The installer runtime has no runtime texture files under native/textures.'
    }
    $licenses = Join-Path $runtimeRoot 'packaging\licenses'
    if (-not (Test-Path -LiteralPath $licenses -PathType Container) -or
        @(Get-ChildItem -LiteralPath $licenses -File -Recurse -ErrorAction SilentlyContinue).Count -eq 0) {
        throw 'The installer runtime has no packaged license files.'
    }
}

function Install-ModFiles {
    param([string]$McDir, [Parameter(Mandatory)] [string]$ModLoader)
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    Write-Info "正在将模组安装到 $McDir"
    if (-not (Test-Path -LiteralPath $McDir))                    { New-Item -ItemType Directory -Path $McDir -Force | Out-Null }
    if (-not (Test-Path -LiteralPath (Join-Path $McDir 'mods'))) { New-Item -ItemType Directory -Path (Join-Path $McDir 'mods') -Force | Out-Null }

    # 先解析并验证新版 JAR，避免损坏的发行包导致升级时丢失现有模组。
    $newJar = Get-DistModJar -ModLoader $ModLoader
    if (-not $newJar) { throw "No $ModLoader rtx-remix-renderer JAR found in $(Join-Path $script:SCRIPT_DIR $provider.ArtifactDirectory)" }
    $runtimeArch = if (Test-HostIsArm64) { 'arm64' } else { 'win64' }
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $sourceArchive = [IO.Compression.ZipFile]::OpenRead($newJar)
    try {
        $runtimeEntry = "native/remix-sdk-$runtimeArch/d3d9.dll"
        $isSelfContained = $null -ne $sourceArchive.GetEntry($runtimeEntry)
        $bundledRuntimeArches = @(
            $sourceArchive.Entries |
                ForEach-Object {
                    if ($_.FullName -match '^native/remix-sdk-([^/]+)/') { $Matches[1] }
                } |
                Sort-Object -Unique
        )
    } finally {
        $sourceArchive.Dispose()
    }
    if (-not $isSelfContained -and $bundledRuntimeArches.Count -ne 0) {
        throw "The selected $ModLoader JAR contains a runtime for $($bundledRuntimeArches -join ', '), but this host requires $runtimeArch."
    }
    if (-not $isSelfContained) {
        $assemblyTimer = [Diagnostics.Stopwatch]::StartNew()
        Write-Info '正在为本机架构组装模组文件，请稍候。'
        $runtimeRoot = Join-Path $script:SCRIPT_DIR 'runtime'
        $selectedSdk = Join-Path $runtimeRoot "native\remix-sdk-$runtimeArch"
        if (-not (Test-Path -LiteralPath (Join-Path $selectedSdk 'd3d9.dll') -PathType Leaf)) {
            throw "The installer runtime is missing native/remix-sdk-$runtimeArch/d3d9.dll."
        }
        $assembledJar = New-SessionTempPath "$($provider.Id)-$runtimeArch.jar"
        $outputStream = [IO.File]::Open(
            $assembledJar,
            [IO.FileMode]::Create,
            [IO.FileAccess]::ReadWrite,
            [IO.FileShare]::None)
        try {
            $outputArchive = [IO.Compression.ZipArchive]::new(
                $outputStream,
                [IO.Compression.ZipArchiveMode]::Create,
                $false)
            try {
                $names = @{}
                $thinArchive = [IO.Compression.ZipFile]::OpenRead($newJar)
                try {
                    foreach ($entry in $thinArchive.Entries) {
                        if (-not $entry.Name) { continue }
                        if ($names.ContainsKey($entry.FullName)) {
                            throw "The $ModLoader component contains duplicate JAR entry '$($entry.FullName)'."
                        }
                        $names[$entry.FullName] = $true
                        $targetEntry = $outputArchive.CreateEntry(
                            $entry.FullName,
                            [IO.Compression.CompressionLevel]::Optimal)
                        $sourceStream = $entry.Open()
                        $output = $targetEntry.Open()
                        try { $sourceStream.CopyTo($output) } finally {
                            $output.Dispose()
                            $sourceStream.Dispose()
                        }
                    }
                } finally {
                    $thinArchive.Dispose()
                }

                $runtimeFiles = @(
                    Get-ChildItem -LiteralPath (Join-Path $runtimeRoot 'native') -File -Recurse |
                        Where-Object {
                            $relative = $_.FullName.Substring($runtimeRoot.Length + 1).Replace('\', '/')
                            -not $relative.StartsWith('native/remix-sdk-') -or
                                $relative.StartsWith("native/remix-sdk-$runtimeArch/")
                        }
                    Get-ChildItem -LiteralPath (Join-Path $runtimeRoot 'packaging\licenses') -File -Recurse
                )
                foreach ($file in $runtimeFiles) {
                    $entryName = $file.FullName.Substring($runtimeRoot.Length + 1).Replace('\', '/')
                    if ($names.ContainsKey($entryName)) {
                        throw "Installer component collision at JAR entry '$entryName'."
                    }
                    $names[$entryName] = $true
                    $targetEntry = $outputArchive.CreateEntry(
                        $entryName,
                        [IO.Compression.CompressionLevel]::Optimal)
                    $sourceStream = [IO.File]::OpenRead($file.FullName)
                    $output = $targetEntry.Open()
                    try { $sourceStream.CopyTo($output) } finally {
                        $output.Dispose()
                        $sourceStream.Dispose()
                    }
                }
            } finally {
                $outputArchive.Dispose()
            }
        } finally {
            $outputStream.Dispose()
        }
        $assembledArchive = [IO.Compression.ZipFile]::OpenRead($assembledJar)
        try {
            foreach ($required in @(
                'META-INF/MANIFEST.MF',
                "native/remix-sdk-$runtimeArch/d3d9.dll",
                "native/remix-sdk-$runtimeArch/remixbridge.dll",
                'native/rtx.conf',
                'rtx-remix-shipped-payload.sha256'
            )) {
                if ($null -eq $assembledArchive.GetEntry($required)) {
                    throw "Assembled $ModLoader JAR is missing '$required'."
                }
            }
        } finally {
            $assembledArchive.Dispose()
        }
        $newJar = $assembledJar
        $assemblyTimer.Stop()
        Write-Info "组装完成，耗时 $([Math]::Round($assemblyTimer.Elapsed.TotalSeconds, 1)) 秒。"
    }

    # 在目标旁暂存新文件，完成模组和加载器配置后才清理旧版本。
    $finalPath  = Join-Path $McDir "mods\$($provider.InstalledJar)"
    $stagedPath = "$finalPath.new"
    $rollbackPath = "$finalPath.rollback"
    if (Test-Path -LiteralPath $stagedPath) { Remove-Item -LiteralPath $stagedPath -Force }
    if (Test-Path -LiteralPath $rollbackPath) { Remove-Item -LiteralPath $rollbackPath -Force }
    Copy-Item -LiteralPath $newJar -Destination $stagedPath -Force -ErrorAction Stop
    $oldJars = @(Get-ChildItem -LiteralPath (Join-Path $McDir 'mods') -Filter 'rtx-remix-renderer-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -ne $stagedPath })
    if (Test-Path -LiteralPath $finalPath) {
        Move-Item -LiteralPath $finalPath -Destination $rollbackPath -Force -ErrorAction Stop
    }
    # 杀毒软件可能暂时锁定或隔离新文件，移动失败时应保留可用的旧版本。
    $moved = $false
    for ($try = 1; $try -le 3 -and -not $moved; $try++) {
        try {
            if (-not (Test-Path -LiteralPath $stagedPath)) {
                Copy-Item -LiteralPath $newJar -Destination $stagedPath -Force -ErrorAction Stop
            }
            Move-Item -LiteralPath $stagedPath -Destination $finalPath -Force -ErrorAction Stop
            $moved = $true
        } catch {
            Write-Trace "Staging attempt $try failed: $($_.Exception.Message)"
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $moved) {
        if (Test-Path -LiteralPath $rollbackPath) {
            Move-Item -LiteralPath $rollbackPath -Destination $finalPath -Force
        }
        throw "Could not place $($provider.InstalledJar) in $(Join-Path $McDir 'mods'): the staged file kept disappearing or stayed locked. Antivirus real-time protection may be quarantining it (check Windows Security > Protection history), or another installer run is still going. Close other installers, allow the file, and run the installer again."
    }
    try {
        & (Join-Path $script:SCRIPT_DIR 'migrate_resource_packs.ps1') `
            -McDir $McDir `
            -LegacyPackName (Split-Path $script:LEGACY_RESOURCE_PACK_PATH -Leaf) `
            -MinecraftVersion $script:MC_VERSION `
            -ModLoader $ModLoader
    } catch {
        Remove-Item -LiteralPath $finalPath -Force -ErrorAction SilentlyContinue
        if (Test-Path -LiteralPath $rollbackPath) {
            Move-Item -LiteralPath $rollbackPath -Destination $finalPath -Force
        }
        throw
    }
    $oldJars | Where-Object { $_.FullName -ne $finalPath } | ForEach-Object {
        Write-Info "正在替换旧版模组 $($_.Name)"
        Remove-Item -LiteralPath $_.FullName -Force
    }
    if (Test-Path -LiteralPath $rollbackPath) { Remove-Item -LiteralPath $rollbackPath -Force }
    Write-Info "已安装 $($provider.InstalledJar)"
}

function Invoke-MoveWithRetry {
    <#
      重试刚写入文件的移动操作，处理 Windows 实时防护造成的短时锁定，不吞掉最终错误。
    #>
    param([Parameter(Mandatory)] [scriptblock]$Move, [string]$Creates)
    $tries = 10
    for ($try = 1; ; $try++) {
        try {
            & $Move
            return
        } catch {
            $cause = $_.Exception.GetBaseException()
            $held = $cause -is [System.IO.IOException] -or $cause -is [System.UnauthorizedAccessException]
            if (-not $held -or $try -ge $tries -or ($Creates -and (Test-Path -LiteralPath $Creates))) { throw }
            Start-Sleep -Milliseconds 300
        }
    }
}

# RTX Remix 高清材质包。
function Get-DistArtPack {
    # 返回本次发行附带的材质包，未附带时返回空值。
    $dir = Join-Path $script:SCRIPT_DIR 'resourcepacks'
    $packs = @(Get-ChildItem -LiteralPath $dir -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match $script:ART_PACK_PATTERN })
    if ($packs.Count -gt 1) { throw "Expected one RTX Remix Materials pack in $dir, found $($packs.Count): $(($packs | ForEach-Object Name) -join ', ')" }
    if ($packs.Count -eq 1) { return $packs[0].FullName }
    return $null
}

function Get-InstalledArtPacks {
    param([string]$McDir)
    return @(Get-ChildItem -LiteralPath (Join-Path $McDir 'resourcepacks') -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match $script:ART_PACK_PATTERN })
}

function Set-ArtPackOption {
    <#
      调整 options.txt 的资源包顺序，迁移已识别的旧包，保持玩家其他资源包的相对位置。
    #>
    param([string]$McDir, [string]$PackName, [switch]$Enable, [string]$BuiltInResourcePack)
    if (-not $BuiltInResourcePack) {
        $BuiltInResourcePack = $script:LOADER_CATALOG[$script:DEFAULT_LOADER_ID].BuiltInResourcePack
    }
    $path = Join-Path $McDir 'options.txt'
    $exists = Test-Path -LiteralPath $path -PathType Leaf
    if (-not $exists -and -not $Enable) { return $false }
    $text = if ($exists) { [IO.File]::ReadAllText($path) } else { '' }
    $match = [regex]::Match($text, '(?m)^resourcePacks:[^\r\n]*')
    $listed = @()
    if ($match.Success) {
        try {
            foreach ($pack in (ConvertFrom-Json $match.Value.Substring('resourcePacks:'.Length) -ErrorAction Stop)) { $listed += [string]$pack }
        } catch {
            Write-Warn "Left $path alone: its resourcePacks line is not a JSON list. Turn RTX Remix Materials on or off in Options, Resource Packs."
            return $null
        }
    }
    $entry = if ($PackName) { "file/$PackName" } else { $null }
    $packs = New-Object System.Collections.Generic.List[string]
    $placed = $false
    foreach ($pack in $listed) {
        if ($pack.StartsWith('file/') -and $pack.Substring(5) -match $script:ART_PACK_PATTERN) {
            if ($entry -and -not $placed) { $packs.Add($entry); $placed = $true }
            continue
        }
        $packs.Add($pack)
    }
    if ($Enable -and $entry -and -not $placed) {
        # 加载器可能将未列出的内置包自动移到首位，需显式指定顺序。
        if (-not $packs.Contains('vanilla')) { $packs.Insert(0, 'vanilla') }
        if (-not $packs.Contains($BuiltInResourcePack)) { $packs.Insert($packs.IndexOf('vanilla') + 1, $BuiltInResourcePack) }
        $packs.Insert($packs.IndexOf($BuiltInResourcePack) + 1, $entry)
        $placed = $true
    }
    if ($exists -and ($packs -join "`n") -ceq ($listed -join "`n")) { return $placed }
    $line = 'resourcePacks:' + (ConvertTo-Json -InputObject @($packs) -Compress)
    if ($match.Success) {
        $updated = $text.Remove($match.Index, $match.Length).Insert($match.Index, $line)
    } elseif ($exists) {
        $newline = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
        $separator = if ($text.Length -gt 0 -and -not $text.EndsWith("`n")) { $newline } else { '' }
        $updated = $text + $separator + $line + $newline
    } else {
        # 未写入的游戏选项由游戏补全为默认值。
        $updated = "version:$($script:MC_DATA_VERSION)`r`n$line`r`n"
    }
    if ($updated -ceq $text) { return $placed }
    $bytes = if ($exists) { [IO.File]::ReadAllBytes($path) } else { @() }
    $bom = $bytes.Length -ge 3 -and $bytes[0] -eq 239 -and $bytes[1] -eq 187 -and $bytes[2] -eq 191
    Write-FileAtomic -Path $path -Content $updated -Bom:$bom
    return $placed
}

function Install-ArtPack {
    <#
      安装发行包所附的高清材质包，只有勾选此项时才执行。
    #>
    param([string]$McDir, [string]$BuiltInResourcePack)
    if (-not $BuiltInResourcePack) {
        $BuiltInResourcePack = $script:LOADER_CATALOG[$script:DEFAULT_LOADER_ID].BuiltInResourcePack
    }
    $packaged = Get-DistArtPack
    if (-not $packaged) {
        Write-Warn 'This download carries no RTX Remix Materials pack, so none was installed.'
        return 'Missing'
    }
    $name = Split-Path $packaged -Leaf
    $installed = @(Get-InstalledArtPacks -McDir $McDir)
    $enable = $installed.Count -eq 0
    $dir = Join-Path $McDir 'resourcepacks'
    $finalPath = Join-Path $dir $name
    $stagedPath = "$finalPath.new"
    try {
        if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force -ErrorAction Stop | Out-Null }
        Copy-Item -LiteralPath $packaged -Destination $stagedPath -Force -ErrorAction Stop
        Invoke-MoveWithRetry -Move { Move-Item -LiteralPath $stagedPath -Destination $finalPath -Force -ErrorAction Stop }
    } catch {
        # 游戏运行时资源包可能被占用。给出警告，让其他步骤继续。
        Remove-Item -LiteralPath $stagedPath -Force -ErrorAction SilentlyContinue
        Write-Warn "Could not place $name in ${dir}: $($_.Exception.Message) Close Minecraft and run the installer again."
        return 'Failed'
    }
    foreach ($old in $installed) {
        if ($old.Name -eq $name) { continue }
        Write-Info "Replacing the older RTX Remix Materials pack $($old.Name)"
        try {
            Remove-Item -LiteralPath $old.FullName -Force -ErrorAction Stop
        } catch {
            # 升级时游戏可能锁定旧包，仍要让下次启动读取新版配置。
            Write-Warn "Could not remove the older $($old.Name) from ${dir}: $($_.Exception.Message) Close Minecraft and run the installer again."
            return 'Failed'
        }
    }
    $on = Set-ArtPackOption -McDir $McDir -PackName $name -Enable:$enable -BuiltInResourcePack $BuiltInResourcePack
    if ($enable) {
        Write-Info "Installed and turned on $name"
        return 'Installed'
    }
    Write-Info "Installed $name"
    if ($on -eq $false) { Write-Info 'RTX Remix Materials stays off, as you left it. Turn it on in Options, Resource Packs.' }
    return 'Updated'
}

# RTX Remix 展示世界。
function Get-DistWorld {
    # 返回发行包中的展示世界压缩文件，未附带时返回空值。
    $dir = Join-Path $script:SCRIPT_DIR 'saves'
    $zips = @(Get-ChildItem -LiteralPath $dir -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match $script:WORLD_ZIP_PATTERN })
    if ($zips.Count -gt 1) { throw "Expected one RTX Remix Showcase World zip in $dir, found $($zips.Count): $(($zips | ForEach-Object Name) -join ', ')" }
    if ($zips.Count -eq 1) { return $zips[0].FullName }
    return $null
}

function Install-ShowcaseWorld {
    <#
      将展示世界解压到游戏的 saves 目录。同名存档可能含玩家进度，不得覆盖。
    #>
    param([string]$McDir)
    try {
        $packaged = Get-DistWorld
    } catch {
        Write-Warn "The RTX Remix Showcase World was not installed: $($_.Exception.Message)"
        return 'Failed'
    }
    if (-not $packaged) {
        Write-Warn 'This download carries no RTX Remix Showcase World, so none was installed.'
        return 'Missing'
    }
    $saves = Join-Path $McDir 'saves'
    $target = Join-Path $saves $script:WORLD_FOLDER_NAME
    if (Test-Path -LiteralPath $target) {
        Write-Info "Kept the $($script:WORLD_FOLDER_NAME) world already in ${saves}. For a fresh copy, rename or delete that folder and run the installer again."
        return 'Kept'
    }
    # 在目标存档旁解压到独立的同卷目录，完成后再整体移动。
    $stage = Join-Path $saves ".rtx-remix-world-$([guid]::NewGuid().ToString('N'))"
    try {
        try {
            # 使用 .NET 解压，避免 Windows PowerShell 5.1 的进度绘制拖慢大型存档安装。
            Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop
            [IO.Compression.ZipFile]::ExtractToDirectory($packaged, $stage)
        } catch {
            # 设置磁盘已满或压缩包损坏的提示，并移除系统错误消息末尾的换行。
            Write-Warn "Could not unpack the RTX Remix Showcase World into ${saves}: $($_.Exception.GetBaseException().Message.Trim()) Check the free space on that drive, or download the installer again."
            return 'Failed'
        }
        $world = Join-Path $stage $script:WORLD_FOLDER_NAME
        if (-not (Test-Path -LiteralPath (Join-Path $world 'level.dat') -PathType Leaf)) {
            Write-Warn "$(Split-Path $packaged -Leaf) holds no $($script:WORLD_FOLDER_NAME)\level.dat, so the RTX Remix Showcase World was not installed."
            return 'Failed'
        }
        try {
            # 安装期间若出现同名存档，应停止移动，防止误覆盖玩家的世界。
            Invoke-MoveWithRetry -Creates $target -Move { [IO.Directory]::Move($world, $target) }
        } catch {
            $reason = $_.Exception.GetBaseException().Message.Trim()
            if (Test-Path -LiteralPath $target) {
                Write-Warn "Could not move the RTX Remix Showcase World into ${saves}: $reason Something else created $target meanwhile, and it was left as it is."
            } else {
                Write-Warn "Could not move the RTX Remix Showcase World into ${saves}: $reason Windows or antivirus software is still scanning the new files. Run the installer again."
            }
            return 'Failed'
        }
    } finally {
        if (Test-Path -LiteralPath $stage) {
            try {
                Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction Stop
            } catch {
                Write-Warn "Could not remove the unpacking folder ${stage}: $($_.Exception.Message) Delete it yourself."
            }
        }
    }
    Write-Info "Installed the RTX Remix Showcase World as $target"
    return 'Installed'
}

function Get-ServersDatHosts {
    <#
      读取大端、未压缩的 servers.dat，提取服务器信息。无法识别的文件保持原样。
    #>
    param([string]$Path)
    $result = @()
    if (-not (Test-Path -LiteralPath $Path)) { return $result }
    try {
        $bytes = [System.IO.File]::ReadAllBytes($Path)
    } catch {
        Write-Trace "Could not read $Path : $($_.Exception.Message)"
        return $result
    }
    if ($bytes.Length -eq 0) { return $result }
    # 通过 0x1F 0x8B 识别 gzip 压缩的 NBT，不在此进程中尝试解压。
    if ($bytes[0] -eq 0x1F -and $bytes.Length -gt 1 -and $bytes[1] -eq 0x8B) {
        Write-Trace "$Path is gzip-compressed NBT; parser doesn't decompress; treating as unknown."
        return $result
    }

    # 读取辅助函数共用已初始化的字节数组、偏移量和长度。
    function _ReadByte { if ($script:_pos -ge $script:_len) { throw 'EOF' }; $v = $script:_bytes[$script:_pos]; $script:_pos++; return $v }
    function _ReadBE16 { if ($script:_pos + 2 -gt $script:_len) { throw 'EOF' }; $v = ([int]$script:_bytes[$script:_pos] -shl 8) -bor [int]$script:_bytes[$script:_pos+1]; $script:_pos += 2; return $v }
    function _ReadBE32 { if ($script:_pos + 4 -gt $script:_len) { throw 'EOF' }; $v = ([int]$script:_bytes[$script:_pos] -shl 24) -bor ([int]$script:_bytes[$script:_pos+1] -shl 16) -bor ([int]$script:_bytes[$script:_pos+2] -shl 8) -bor [int]$script:_bytes[$script:_pos+3]; $script:_pos += 4; return $v }
    function _ReadName { $nlen = _ReadBE16; if ($nlen -eq 0) { return '' }; $n = [System.Text.Encoding]::UTF8.GetString($script:_bytes, $script:_pos, $nlen); $script:_pos += $nlen; return $n }
    function _ReadString { $slen = _ReadBE16; if ($slen -eq 0) { return '' }; $s = [System.Text.Encoding]::UTF8.GetString($script:_bytes, $script:_pos, $slen); $script:_pos += $slen; return $s }
    function _SkipPayload {
        param([int]$TagId)
        switch ($TagId) {
            1  { $null = _ReadByte }                                # TAG_Byte
            2  { $null = _ReadBE16 }                                # TAG_Short
            3  { $null = _ReadBE32 }                                # TAG_Int
            4  { $script:_pos += 8 }                                # TAG_Long
            5  { $script:_pos += 4 }                                # TAG_Float
            6  { $script:_pos += 8 }                                # TAG_Double
            7  { $n = _ReadBE32; $script:_pos += $n }               # TAG_ByteArray
            8  { $null = _ReadString }                              # TAG_String
            9  {
                $inner = _ReadByte; $cnt = _ReadBE32
                for ($i=0; $i -lt $cnt; $i++) { _SkipPayload $inner }
            }
            10 { # TAG_Compound，跳过具名标签直到 TAG_End
                while ($true) {
                    $tid = _ReadByte; if ($tid -eq 0) { break }
                    $null = _ReadName
                    _SkipPayload $tid
                }
            }
            11 { $n = _ReadBE32; $script:_pos += ($n * 4) }          # TAG_IntArray
            12 { $n = _ReadBE32; $script:_pos += ($n * 8) }          # TAG_LongArray
            default { throw "Unknown NBT tag id $TagId at offset $($script:_pos - 1)" }
        }
    }

    try {
        $script:_bytes = $bytes
        $script:_pos   = 0
        $script:_len   = $bytes.Length

        $rootTag = _ReadByte
        if ($rootTag -ne 10) { return $result }        # 必须为 TAG_Compound
        $null = _ReadName                              # 根标签名，通常为空

        # 遍历根复合标签，查找 servers 复合标签列表。
        while ($script:_pos -lt $script:_len) {
            $tid = _ReadByte
            if ($tid -eq 0) { break }
            $name = _ReadName
            if ($tid -eq 9 -and $name -eq 'servers') {
                $inner = _ReadByte
                $cnt = _ReadBE32
                if ($inner -ne 10) { return $result }  # 必须为复合标签列表
                for ($i=0; $i -lt $cnt; $i++) {
                    # 列表内的复合标签没有名称，逐项读取字段。
                    $entryIp = $null
                    while ($true) {
                        $etid = _ReadByte
                        if ($etid -eq 0) { break }
                        $ename = _ReadName
                        if ($etid -eq 8 -and $ename -eq 'ip') {
                            $entryIp = _ReadString
                        } else {
                            _SkipPayload $etid
                        }
                    }
                    if ($entryIp) { $result += $entryIp }
                }
                return $result  # 已找到并读取完整服务器列表
            } else {
                _SkipPayload $tid
            }
        }
    } catch {
        Write-Trace "NBT parse error in $Path : $($_.Exception.Message). Treating as unknown."
        return @()
    } finally {
        Remove-Variable -Name _bytes, _pos, _len -Scope Script -ErrorAction SilentlyContinue
    }
    return $result
}

function Test-ServersDatContainsHost {
    <#
      检查服务器列表中是否已存在指定主机，比较时忽略主机名大小写。
    #>
    param([string]$Path, [string]$ServerHost)
    $hosts = Get-ServersDatHosts -Path $Path
    foreach ($h in $hosts) {
        $hostOnly = ($h -split ':', 2)[0]
        $targetOnly = ($ServerHost -split ':', 2)[0]
        if ($hostOnly -ieq $targetOnly) { return $true }
    }
    return $false
}

function Write-ServersDat {
    <#
      以未压缩的大端 NBT 格式写入仅包含一个服务器条目的最小 servers.dat。
    #>
    param(
        [Parameter(Mandatory)] [string]$Path,
        [Parameter(Mandatory)] [string]$ServerHost,
        [Parameter(Mandatory)] [string]$ServerName
    )

    # NBT 使用大端字节序，需转换 BinaryWriter 的默认小端输出。
    $fs = [System.IO.File]::Open($Path, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write)
    try {
        $bw = [System.IO.BinaryWriter]::new($fs, [System.Text.Encoding]::UTF8, $true)
        try {
            function _WriteNameBytes([System.IO.BinaryWriter]$w, [string]$name) {
                $nb = [System.Text.Encoding]::UTF8.GetBytes($name)
                $lenBE = [System.Net.IPAddress]::HostToNetworkOrder([int16]$nb.Length)
                $w.Write([int16]$lenBE)
                if ($nb.Length -gt 0) { $w.Write($nb) }
            }
            function _WriteStringTag([System.IO.BinaryWriter]$w, [string]$tagName, [string]$value) {
                $w.Write([byte]8)               # TAG_String
                _WriteNameBytes $w $tagName
                _WriteNameBytes $w $value        # 数据同样是带长度前缀的 UTF-8 字符串
            }

            # 根复合标签名称为空。
            $bw.Write([byte]10)                 # TAG_Compound
            _WriteNameBytes $bw ''

            # servers 列表包含一个复合标签。
            $bw.Write([byte]9)                  # TAG_List
            _WriteNameBytes $bw 'servers'
            $bw.Write([byte]10)                 # 内部类型为 TAG_Compound
            $countBE = [System.Net.IPAddress]::HostToNetworkOrder([int32]1)
            $bw.Write([int32]$countBE)           # 只有一个条目

            # 列表内的服务器条目为匿名复合标签。
            _WriteStringTag $bw 'ip'   $ServerHost
            _WriteStringTag $bw 'name' $ServerName
            $bw.Write([byte]0)                  # 条目末尾的 TAG_End

            $bw.Write([byte]0)                  # 根标签末尾的 TAG_End
        } finally {
            $bw.Dispose()
        }
    } finally {
        $fs.Dispose()
    }
}

function Install-DevServer {
    <#
      仅在显式指定开发服务器且目标列表允许初始化时写入，不覆盖已有服务器。
    #>
    param(
        [Parameter(Mandatory)] [string]$McDir,
        [Parameter(Mandatory)] [string]$ServerHost,
        [string]$ServerName = 'NVIDIA RTX Remix Dev'
    )
    $serversDat = Join-Path $McDir 'servers.dat'
    if (Test-Path -LiteralPath $serversDat) {
        if (Test-ServersDatContainsHost -Path $serversDat -ServerHost $ServerHost) {
            Write-Info "Dev server '$ServerHost' is already in $serversDat; no change."
        } else {
            Write-Warn "Not modifying existing $serversDat. Add '$ServerHost' manually via the in-game Multiplayer menu if you want it alongside your existing servers."
        }
        return
    }
    if (-not (Test-Path -LiteralPath $McDir)) {
        New-Item -ItemType Directory -Path $McDir -Force | Out-Null
    }
    try {
        Write-ServersDat -Path $serversDat -ServerHost $ServerHost -ServerName $ServerName
        Write-Info "Added server '$ServerName' ($ServerHost) to the instance's saved server list."
    } catch {
        Write-Err "Failed to write servers.dat: $($_.Exception.Message). Add '$ServerHost' manually from the in-game Multiplayer menu."
    }
}

function Invoke-InstallItem {
    # 执行勾选项并收集结果，每一步自行报告错误。
    param([string]$Name, [scriptblock]$Step)
    try {
        return @(& $Step)[-1]
    } catch {
        Write-Warn "$Name was not installed: $($_.Exception.Message)"
        return 'Failed'
    }
}

function Invoke-InstallOrUpgrade {
    param([string]$PreferredLauncher, [string]$PreferredModLoader, [switch]$Unattended, [string]$Mode)
    # 交互安装直接显示第一步，无人值守日志以标题开头。
    if ($Unattended) { Write-Banner -Title "RTX Remix for Minecraft - $Mode" -Subtitle "v$($script:APP_VERSION)" }
    # 安装、升级和修复共用步骤，用标题区分当前操作。
    $presets = Get-InstallItemPresets -Unattended:$Unattended -ModChoice $Mod -ArtPackChoice $ArtPack -WorldChoice $World
    # 无人值守时只按命令行参数确定安装项。
    if ($Unattended -and -not ($presets.Mod -or $presets.ArtPack -or $presets.World)) {
        Write-Err 'Nothing to install: -Mod Skip needs -ArtPack Install or -World Install.'
        return 2
    }
    Start-StepCounter -Total (Get-InstallStepCount -Items $presets)

    Write-Step '检查运行环境'
    if (-not (Test-ElevationAllowed)) { return 1 }
    $state = Get-LauncherState
    # 读取完整状态，供启动器选择步骤识别已安装的实例。
    $detected = Get-DetectedState

    Write-Step '选择启动器'
    # 只有升级和修复优先使用已安装的启动器，首次安装允许重新选择。
    $biasUpgrade = ($Mode -in @('Upgrade', 'Repair'))
    $launcher = Select-Launcher -State $state -Preferred $PreferredLauncher -Unattended:$Unattended -DetectedState $detected -BiasToInstalledLauncher:$biasUpgrade
    Write-Info "已选择启动器    $($script:C_BOLD)$launcher$($script:C_RESET)"
    $ticked = Select-InstallItems -Launcher $launcher -Unattended:$Unattended -ModLoader $PreferredModLoader -ModChoice $Mod -ArtPackChoice $ArtPack -WorldChoice $World
    $script:StepTotal = Get-InstallStepCount -Items $ticked

    if ($ticked.Mod) { Write-Step '选择模组加载器' }
    $selectedLoader = Select-ModLoader -Preferred $PreferredModLoader -Unattended:$Unattended -Mode $Mode -Launcher $launcher -DetectedState $detected
    $provider = Get-LoaderProvider -ModLoader $selectedLoader
    $probeDataDir = if ($state.PrismDataDir) { $state.PrismDataDir } else { $script:PRISM_PORTABLE_DIR }
    $installerJava = $null
    if ($ticked.Mod) {
        Test-ModInstallPayload -ModLoader $selectedLoader
        Write-Step '检查游戏使用的 Java'
        $installerJava = Select-GameJava -Preferred $JavaPath -Unattended:$Unattended
    }
    if ($launcher -eq 'Microsoft') {
        if ($ticked.Mod) { Wait-MinecraftLauncherClosed -Unattended:$Unattended }
        Select-MsTarget -ModLoader $selectedLoader -Unattended:$Unattended
    }
    if ($ticked.Mod) {
        $mcDir = Get-McDirForLauncher -Launcher $launcher -PrismDataDir $probeDataDir -ModLoader $selectedLoader
    } else {
        $mcDir = Get-ContentOnlyMcDir -Launcher $launcher -PrismDataDir $state.PrismDataDir -ModLoader $selectedLoader
        if (-not $mcDir) {
            Write-Err "$launcher 尚未创建游戏目录，请先安装 RTX Remix Renderer。"
            return 1
        }
    }

    # 在下载或改动玩家文件前展示实际写入目录和启动程序。
    Write-Host ''
    Write-Host "  $($script:C_BOLD)确认安装内容$($script:C_RESET)"
    Write-Host "  Minecraft $($script:MC_VERSION)    $launcher    $selectedLoader $($provider.LoaderVersion)"
    Write-Host "  游戏目录    $mcDir"
    if ($launcher -eq 'Microsoft') {
        Write-Host "  启动配置    $($script:MS_TARGET.Name)（$($script:MS_TARGET.Key)）"
        Write-Host "  配置文件    $($script:MS_TARGET.Path)"
    }
    if ($ticked.Mod) {
        $javaHint = if ($installerJava) { Split-Path -Parent $installerJava } else { "将下载到 $($script:MANAGED_JDK_DIR)" }
        Write-Host "  Java $($script:JAVA_TARGET)     $javaHint"
        Write-Host "  渲染模组    $($provider.InstalledJar)"
        if ($script:PROJECT_CATALOG[$script:MC_VERSION].State.loaders.($provider.Id).supportTier -eq 'experimental') {
            Write-Warn '这是实验性适配。建议使用独立游戏目录并先备份存档。'
        }
        if ($script:KEEP_LAUNCHER_JVM -and $launcher -eq 'Microsoft') {
            Write-Host '  启动参数    保留已有设置，未指定时使用游戏默认值。'
        }
        $installed = Get-InstalledModVersion -McDir $mcDir
        if ($installed) { Write-Warn "将替换此目录下的 RTX Remix 模组（$installed）。" }
        if ($launcher -eq 'Microsoft' -and $script:MS_TARGET.Version -and $script:MS_TARGET.Version -ne $provider.VersionId) {
            Write-Warn "所选配置的加载器将从 $($script:MS_TARGET.Version) 改为 $($provider.VersionId)。"
        }
    }
    if ($ticked.ArtPack) { Write-Host '  材质包      RTX Remix Materials' }
    if ($ticked.World) { Write-Host '  展示世界    RTX Remix Showcase World（保留已有同名存档）' }
    if (-not $Unattended -and -not (Confirm-YesNo -Prompt '确认安装？按 Y 继续，按 N 或 Esc 取消' -DefaultNo)) {
        throw 'Cancelled by user.'
    }
    if ($ticked.Mod) {
        if (-not $installerJava) {
            Install-ManagedJdk
            $installerJava = Resolve-GameJava -Path $script:MANAGED_JDK_DIR
        }
        if ($launcher -eq 'Prism') {
            Test-PathLengthBudget -PrismDataDir $probeDataDir
            $instanceDir = Get-PrismInstanceDir -DataDir $probeDataDir
            $metadata = @(
                (Join-Path $instanceDir 'mmc-pack.json')
                (Join-Path $instanceDir 'instance.cfg')
                (Join-Path $instanceDir $script:PRISM_INSTALLER_RECORD)
                $script:PRISM_DATA_DIR_RECORD
            )
        } else {
            $metadata = @(Get-MsLauncherProfilesPath)
        }
        $snapshots = @(foreach ($file in $metadata) { New-FileSnapshot -Path $file })
        try {
            Write-Step '配置启动器'
            if ($launcher -eq 'Prism') {
                $null = Initialize-Prism -State $state -JavaExe $installerJava -Unattended:$Unattended -ModLoader $selectedLoader
            } else {
                Initialize-MicrosoftLauncher -JavaExe $installerJava -Unattended:$Unattended -ModLoader $selectedLoader
            }
            Write-Step '组装并安装模组，预计需要一分钟'
            Install-ModFiles -McDir $mcDir -ModLoader $selectedLoader
            $script:ModFilesCopied = $true
        } catch {
            foreach ($snapshot in $snapshots) {
                try { Restore-FileSnapshot -Snapshot $snapshot }
                catch { Write-Warn "无法还原 $($snapshot.Path)，请检查备份。$($_.Exception.Message)" }
            }
            throw
        }
    }

    # 各勾选项独立执行，全部结束后汇总失败状态。
    $failedItems = @()
    $worldResult = $null
    if ($ticked.ArtPack) {
        Write-Step '安装 RTX Remix 材质包'
        $builtInPack = (Get-LoaderProvider -ModLoader $selectedLoader).BuiltInResourcePack
        $packResult = Invoke-InstallItem -Name 'RTX Remix Materials' -Step {
            Install-ArtPack -McDir $mcDir -BuiltInResourcePack $builtInPack
        }
        if ($packResult -eq 'Failed') { $failedItems += 'RTX Remix Materials' }
    }
    if ($ticked.World) {
        Write-Step '安装 RTX Remix 展示世界'
        $worldResult = Invoke-InstallItem -Name 'RTX Remix Showcase World' -Step { Install-ShowcaseWorld -McDir $mcDir }
        if ($worldResult -eq 'Failed') { $failedItems += 'RTX Remix Showcase World' }
    }

    # 只有显式指定 DevServer 才添加服务器。保留玩家已有的服务器列表。
    $serversDatPath = Join-Path $mcDir 'servers.dat'
    if ($DevServer) {
        if (Test-ServersDatContainsHost -Path $serversDatPath -ServerHost $DevServer) {
            Write-Info "Dev server '$DevServer' already in $serversDatPath; nothing to do."
        } else {
            Install-DevServer -McDir $mcDir -ServerHost $DevServer
        }
    }

    Write-FinalInstructions -Launcher $launcher -PrismDataDir $state.PrismDataDir -ModLoader $selectedLoader -Unattended:$Unattended -World:($worldResult -in 'Installed', 'Kept') -Failed $failedItems
    # 无人值守模式不打开应用窗口。
    if (-not $Unattended -and (Confirm-YesNo -Prompt '现在打开启动器？')) { Start-InstalledLauncher -Launcher $launcher -PrismDataDir $state.PrismDataDir }
    if ($failedItems.Count -gt 0) { return 1 }
    return 0
}

function Wait-MinecraftLauncherClosed {
    # 启动器退出时会重写配置。应在它退出后才读取准备修改的那一份。
    param([switch]$Unattended)
    $sessionId = (Get-Process -Id $PID).SessionId
    $running = { Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.SessionId -eq $sessionId -and ($_.Name -eq 'MinecraftLauncher' -or $_.Path -like '*\Microsoft.4297127D64EC6_*\Minecraft.exe') } }
    if (-not (& $running)) { return }
    if ($Unattended) { throw '请先退出 Minecraft 官方启动器，再重新安装。' }
    Write-Warn '请退出 Minecraft 官方启动器，关闭后自动继续。按 Esc 取消。'
    while (& $running) {
        if ([Console]::KeyAvailable -and [Console]::ReadKey($true).Key -eq [ConsoleKey]::Escape) {
            throw 'Cancelled by user.'
        }
        Start-Sleep -Milliseconds 500
    }
    Write-Info 'Minecraft 官方启动器已关闭。'
}

function Start-InstalledLauncher {
    # 安装完成后可打开选中的启动器。启动失败不影响已完成的安装。
    param([string]$Launcher, [string]$PrismDataDir)
    try {
        if ($Launcher -eq 'Prism') {
            # 便携版的 prismlauncher.exe 位于数据目录旁。
            $exe = Join-Path $(if ($PrismDataDir) { $PrismDataDir } else { $script:PRISM_PORTABLE_DIR }) 'prismlauncher.exe'
            if (-not (Test-Path -LiteralPath $exe)) { $exe = Find-PrismExe }
            if (-not $exe) { Write-Warn '找不到 prismlauncher.exe，请手动打开 Prism Launcher。'; return }
            Write-Info '正在打开 Prism Launcher。'
            $startArgs = @{ FilePath = $exe; WorkingDirectory = (Split-Path -Parent $exe) }
            # 自定义数据目录需要显式传递 --dir，默认和便携目录无需传递。
            $dir = if ($PrismDataDir) { $PrismDataDir.TrimEnd('\') } else { $null }
            if ($dir -and $dir -ne (Split-Path -Parent $exe) -and $dir -ne (Join-Path $env:APPDATA 'PrismLauncher')) {
                $startArgs.ArgumentList = '--dir "{0}"' -f ($PrismDataDir -replace '(\\+)$', '$1$1')
            }
            # Prism 会向启动它的控制台输出日志，应避免这些日志覆盖安装界面。
            if ($startArgs.ContainsKey('ArgumentList')) {
                # 资源管理器不能传递 --dir，改用两个不同文件分别重定向输出流。
                Get-ChildItem $env:TEMP -Filter 'rtx-remix-prism-*.log' -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
                $logBase = Join-Path $env:TEMP "rtx-remix-prism-$([guid]::NewGuid().ToString('N').Substring(0, 8))"
                $startArgs.RedirectStandardOutput = "$logBase-out.log"
                $startArgs.RedirectStandardError = "$logBase-err.log"
                Start-Process @startArgs
            } else {
                # 由资源管理器打开的 Prism 不占用安装器的控制台，安装器退出后仍可运行。
                Start-Process explorer.exe -ArgumentList ('"{0}"' -f $exe)
            }
        } else {
            $exe = @(
                (Join-Path ${env:ProgramFiles(x86)} 'Minecraft Launcher\MinecraftLauncher.exe'),
                (Join-Path $env:ProgramFiles 'Minecraft Launcher\MinecraftLauncher.exe')
            ) | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
            Write-Info '正在打开 Minecraft 官方启动器。'
            if ($exe) {
                Start-Process -FilePath $exe
            } else {
                # Microsoft Store 版。
                Start-Process 'shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft'
            }
        }
    } catch {
        Write-Warn "无法启动，请手动打开启动器。$($_.Exception.Message)"
    }
}

function Write-FinalInstructions {
    # World 控制存档位置提示，Failed 标明安装失败的勾选项。
    param([string]$Launcher, [string]$PrismDataDir, [string]$ModLoader, [switch]$Unattended, [switch]$World, [string[]]$Failed = @())
    if ($Failed.Count -gt 0) {
        $msg   = 'RTX Remix 部分项目安装失败'
        $color = $script:C_YELLOW
        $glyph = [char]0x26A0
        $icon  = $script:ICON_WARN
    } else {
        $msg   = 'RTX Remix 安装完成'
        $color = $script:C_GREEN
        $glyph = [char]0x2713
        $icon  = $script:ICON_OK
    }
    $inner = 66
    $leading = "   $glyph  "
    $consumed = $leading.Length + (Get-DisplayWidth $msg)
    $trailing = ' ' * [math]::Max(0, $inner - $consumed)

    $bar  = "$color$([char]0x2551)$($script:C_RESET)"
    $top  = "$color$([char]0x2554)$([string][char]0x2550 * $inner)$([char]0x2557)$($script:C_RESET)"
    $bot  = "$color$([char]0x255A)$([string][char]0x2550 * $inner)$([char]0x255D)$($script:C_RESET)"
    $blank = "$bar$(' ' * $inner)$bar"

    Write-Host ''
    Write-Host $top
    Write-Host $blank
    # 只为框内文字与图标着色，边框保持原色。
    $contentLeading = "   $icon  "
    Write-Host "$bar$contentLeading$($script:C_BOLD)$msg$($script:C_RESET)$trailing$bar"
    Write-Host $blank
    Write-Host $bot
    foreach ($item in $Failed) { Write-Warn "$item 未能安装，请查看上方提示。" }
    Write-Host ''
    Write-Host "$($script:C_BOLD)启动游戏$($script:C_RESET)"
    Write-Host ''
    if ($Launcher -eq 'Prism') {
        if ($PrismDataDir -eq $script:PRISM_PORTABLE_DIR) {
            Write-Host "  $($script:ICON_INFO) Prism 位置    $(Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe')"
        }
        Write-Host "  $($script:ICON_INFO) 在 Prism 登录微软账号，选择实例「$($script:PRISM_INSTANCE_NAME)」并启动。"
    } else {
        $profileName = $script:MS_TARGET.Name
        Write-Host "  $($script:ICON_INFO) 在官方启动器登录微软账号，选择「Minecraft Java 版」。"
        Write-Host "  $($script:ICON_INFO) 选择配置「$profileName」并点击「开始游戏」。"
    }
    if ($World) { Write-Host "  $($script:ICON_INFO) 打开「单人游戏」并选择 $($script:WORLD_FOLDER_NAME)。" }
    Write-Host "  $($script:ICON_INFO) 进入世界后，在聊天栏输入 $($script:C_NVGREEN)/rtx status$($script:C_RESET) 查看渲染状态。"
    Write-Host ''
}

# 卸载。
function Invoke-Uninstall {
    param([string]$PreferredLauncher, [string]$PreferredModLoader, [switch]$Unattended, [switch]$AcknowledgeDataLoss)
    if ($Unattended) { Write-Banner -Title 'RTX Remix for Minecraft - Uninstall' -Subtitle "v$($script:APP_VERSION)" }
    $detected = Get-DetectedState
    $launcherChoice = Select-LauncherForUninstall -State $detected -Preferred $PreferredLauncher -Unattended:$Unattended
    if (-not $launcherChoice) { Write-Info '已取消。'; return 0 }
    $loaderChoice = $null
    if ($launcherChoice -ne 'Both' -or $PreferredModLoader) {
        $loaderChoice = Select-ModLoader -Preferred $PreferredModLoader -Unattended:$Unattended -Mode Uninstall `
            -Launcher $(if ($launcherChoice -eq 'Both') { $null } else { $launcherChoice }) -DetectedState $detected
    }

    # 同时确定启动器、加载器与游戏目录，两个启动器可能安装不同加载器。
    $targets = @()
    if ($launcherChoice -in @('Prism', 'Both')) {
        if ($detected.PrismDataDir) {
            $targetLoader = if ($loaderChoice) { $loaderChoice } else { $detected.ModLoaders['Prism'] }
            if (-not (Test-LoaderName $targetLoader)) {
                throw 'Cannot determine the Prism installation loader. Uninstall each loader explicitly with -ModLoader.'
            }
            $targets += [pscustomobject]@{
                Launcher = 'Prism'
                Loader   = $targetLoader
                McDir    = Join-Path (Get-PrismInstanceDir -DataDir $detected.PrismDataDir) '.minecraft'
            }
        }
    }
    if ($launcherChoice -in @('Microsoft', 'Both')) {
        $targetLoader = if ($loaderChoice) { $loaderChoice } else { $detected.ModLoaders['Microsoft'] }
        if (-not (Test-LoaderName $targetLoader)) {
            throw 'Cannot determine the Microsoft installation loader. Uninstall each loader explicitly with -ModLoader.'
        }
        if (@(Get-MsProfileFiles).Count) {
            Select-MsTarget -ModLoader $targetLoader -Unattended:$Unattended
        }
        $targets += [pscustomobject]@{
            Launcher = 'Microsoft'
            Loader   = $targetLoader
            McDir    = Get-McDirForLauncher -Launcher Microsoft -ModLoader $targetLoader
        }
    }

    # 排除未安装模组的目标，全部排除时提示用户。
    $actionable = @($targets | Where-Object { Get-InstalledModVersion -McDir $_.McDir -ModLoader $_.Loader })
    if ($actionable.Count -eq 0) {
        Write-Warn "所选启动配置中没有找到 RTX Remix，无需卸载。"
        return 0
    }

    foreach ($t in $actionable) {
        $ver = Get-InstalledModVersion -McDir $t.McDir -ModLoader $t.Loader
        Write-Info "$($t.Launcher): found $($t.Loader) $ver  ($($t.McDir))"
    }

    if ($Unattended) {
        if (-not $AcknowledgeDataLoss) {
            Write-Err '-AcknowledgeDataLoss is required alongside -Unattended for uninstall (safety guard).'
            return 2
        }
    } else {
        Write-Host ''
        Write-Host '  将从每个目标中删除以下文件'
        foreach ($t in $actionable) {
            Write-Host "    - $($script:C_DIM)$($t.Launcher): <mc>/mods/rtx-remix-renderer-* ($($t.Loader))$($script:C_RESET)"
        }
        Write-Host "    - $($script:C_DIM)<mc>/remix-sdk/, <mc>/rtx.conf, <mc>/.rtx-remix-version$($script:C_RESET)"
        Write-Host "    - $($script:C_DIM)<mc>/textures/overcast_thunderstorm_bc6u.dds 及旧版的 water_normals_flipbook.dds$($script:C_RESET)"
        Write-Host "    - $($script:C_DIM)<mc>/resourcepacks/RTX-Remix-Materials-*.zip$($script:C_RESET)（材质包及其在 options.txt 中的条目）"
        Write-Host "    - $($script:C_DIM)<mc>/resourcepacks/RtxRemix-LabPBR/$($script:C_RESET)（若存在旧版本遗留的基础包）"
        Write-Host '  保留以下文件'
        Write-Host "    - $($script:C_DIM)<mc>/rtx-remix/mods/minecraft-logic/$($script:C_RESET)（自定义光照配置）"
        Write-Host "    - $($script:C_DIM)<mc>/saves/$($script:WORLD_FOLDER_NAME)/$($script:C_RESET)（RTX Remix 展示世界）"
        if (-not (Confirm-YesNo -Prompt '确认卸载？' -DefaultNo)) {
            Write-Info '已取消。'
            return 0
        }
    }

    foreach ($t in $actionable) {
        Write-Info "正在从 $($t.Launcher) 卸载。"
        Remove-ModArtifacts -McDir $t.McDir -Launcher $t.Launcher -ModLoader $t.Loader
    }
    Write-Info '模组文件已移除。'

    if (-not $Unattended) {
        # 深度清理只列出磁盘上实际存在的可选项。
        $touchedPrism = @($actionable | Where-Object { $_.Launcher -eq 'Prism' }).Count -gt 0
        $hasManagedJdk = Test-Path -LiteralPath (Join-Path $script:MANAGED_JDK_DIR 'bin\java.exe')
        $hasPortable   = Test-Path -LiteralPath (Join-Path $script:PRISM_PORTABLE_DIR 'prismlauncher.exe')

        $menuItems = @(
            [pscustomobject]@{ Label = '保留其余文件'; Hint = '仅删除模组文件'; Value = 'none' }
        )
        if ($hasManagedJdk) {
            $jdkHint = "Adoptium JDK $($script:JAVA_TARGET) 位于 $($script:MANAGED_JDK_DIR)"
            $jdkHint += '（移除后，引用它的启动配置需重新选择 Java）'
            $menuItems += [pscustomobject]@{ Label = '删除向导安装的 Java'; Hint = $jdkHint; Value = 'jdk' }
        }
        if ($touchedPrism -and $hasPortable) {
            $menuItems += [pscustomobject]@{ Label = '删除向导安装的 Prism 便携版'; Hint = "$($script:PRISM_PORTABLE_DIR)"; Value = 'prism' }
        }
        if ($touchedPrism -and $detected.PrismDataDir) {
            $instancePath = Get-PrismInstanceDir -DataDir $detected.PrismDataDir
            if (Test-Path -LiteralPath $instancePath) {
                $menuItems += [pscustomobject]@{ Label = '删除 RTX Remix 的 Prism 实例'; Hint = '同时删除其世界，保留 Prism 和其他实例'; Value = 'instance' }
            }
        }
        if ($touchedPrism -and ($hasManagedJdk -or $hasPortable -or ($detected.PrismDataDir -and (Test-Path -LiteralPath (Get-PrismInstanceDir -DataDir $detected.PrismDataDir))))) {
            $menuItems += [pscustomobject]@{ Label = '全部删除'; Hint = '实例及其世界、向导安装的 Java 和 Prism 便携版'; Value = 'all' }
        }

        if ($menuItems.Count -gt 1) {
            $extras = Invoke-Menu -Title '  可选清理操作，请确认是否删除其他文件' -Items $menuItems
            switch ($extras) {
                'jdk'      { Remove-ManagedJdk }
                'prism'    { Remove-PrismPortable }
                'instance' { Remove-PrismInstance -DataDir $detected.PrismDataDir }
                'all' {
                    Remove-PrismInstance -DataDir $detected.PrismDataDir
                    Remove-ManagedJdk
                    Remove-PrismPortable
                }
            }
        }
    }

    Write-Host ''
    Write-Host "  $($script:ICON_OK) $($script:C_GREEN)卸载完成。$($script:C_RESET)"
    return 0
}

function Remove-ModArtifacts {
    param(
        [string]$McDir,
        [ValidateSet('Prism','Microsoft')] [string]$Launcher,
        [string]$ModLoader
    )
    if (-not $ModLoader) {
        $ModLoader = $script:LOADER_CATALOG[$script:DEFAULT_LOADER_ID].DisplayName
    }
    $provider = Get-LoaderProvider -ModLoader $ModLoader
    if (-not (Test-Path -LiteralPath $McDir)) { return }

    Get-ChildItem -LiteralPath (Join-Path $McDir 'mods') -Filter 'rtx-remix-renderer-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { (Get-ModArtifactLoader -FileName $_.Name) -eq $provider.DisplayName } |
        ForEach-Object { Write-Info "正在删除 $($_.Name)"; Remove-Item -LiteralPath $_.FullName -Force }

    $remainingMod = @(Get-ChildItem -LiteralPath (Join-Path $McDir 'mods') -Filter 'rtx-remix-renderer-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '-(sources|dev|javadoc)\.jar$' })
    if ($remainingMod.Count -eq 0) {
        foreach ($path in @(
            (Join-Path $McDir 'remix-sdk')
            (Join-Path $McDir 'rtx.conf')
            (Join-Path $McDir '.rtx-remix-version')
            (Join-Path $McDir 'textures\water_normals_flipbook.dds')
            (Join-Path $McDir 'textures\overcast_thunderstorm_bc6u.dds')
            (Join-Path $McDir $script:LEGACY_RESOURCE_PACK_PATH)
        )) {
            if (Test-Path -LiteralPath $path) {
                Write-Info "Removing $((Split-Path $path -Leaf))"
                Remove-Item -LiteralPath $path -Recurse -Force
            }
        }
    } else {
        Write-Info '仍有其他加载器的渲染模组，已保留共用的 RTX Remix 运行时文件。'
    }
    foreach ($pack in (Get-InstalledArtPacks -McDir $McDir)) {
        Write-Info "Removing $($pack.Name)"
        Remove-Item -LiteralPath $pack.FullName -Force
    }
    $null = Set-ArtPackOption -McDir $McDir -PackName ''
    # 展示世界可能包含玩家的进度，始终保留。
    $saves = Join-Path $McDir 'saves'
    if (Test-Path -LiteralPath (Join-Path $saves $script:WORLD_FOLDER_NAME)) {
        Write-Info "已保留 ${saves} 中的 $($script:WORLD_FOLDER_NAME) 世界。确认不再需要后可手动删除该存档。"
    }
}

function Remove-ManagedJdk {
    if (Test-Path -LiteralPath $script:MANAGED_JDK_DIR) {
        Remove-Item -LiteralPath $script:MANAGED_JDK_DIR -Recurse -Force
        Write-Info "已移除向导管理的 JDK，原位置为 $($script:MANAGED_JDK_DIR)"
    }
}

function Remove-PrismPortable {
    if (Test-Path -LiteralPath $script:PRISM_PORTABLE_DIR) {
        Remove-Item -LiteralPath $script:PRISM_PORTABLE_DIR -Recurse -Force
        Write-Info "已移除 Prism 便携版，原位置为 $($script:PRISM_PORTABLE_DIR)"
    }
}

function Remove-PrismInstance {
    param([string]$DataDir, [string]$InstanceName = $script:PRISM_INSTANCE_NAME)
    if (-not $DataDir) { return }
    $path = Get-PrismInstanceDir -DataDir $DataDir -InstanceName $InstanceName
    if (Test-Path -LiteralPath $path) {
        Remove-Item -LiteralPath $path -Recurse -Force
        Write-Info "已移除 Prism 实例，原位置为 $path"
    }
    # 此记录仅用于在后续操作中找到实例。
    if ((Read-PrismDataDirRecord) -eq $DataDir) { Remove-Item -LiteralPath $script:PRISM_DATA_DIR_RECORD -Force }
}

# 导出前排除临时文件和隐私数据，路径相对于实例目录。
$script:EXPORT_STRIP_PATHS = @(
    # 不导出玩家个人进度。
    '.minecraft\logs'
    '.minecraft\crash-reports'
    '.minecraft\saves'
    '.minecraft\screenshots'
    # 服务器地址和 Realms 会话可能含 IP 地址或会话令牌。
    '.minecraft\servers.dat'
    '.minecraft\servers.dat_old'
    '.minecraft\realms_persistence.json'
    '.minecraft\usercache.json'
    '.minecraft\usernamecache.json'
    # 首次启动可重新下载，无需导出。
    '.minecraft\libraries'
    '.minecraft\assets'
    '.minecraft\.cache'
    '.minecraft\natives'
    # 不导出 Prism 在实例下生成的临时文件和缓存。
    '.mmc-auto.json'
    'instance.cfg.bak'
    'mmc-pack.json.bak'
)

function Test-PathOutputValid {
    <#
      验证导出目标，成功时返回规范化的绝对路径。排除 Windows 设备名称与非法文件名。
    #>
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { throw '导出路径不能为空。' }
    try { $full = [System.IO.Path]::GetFullPath($Path) }
    catch { throw "导出路径无效。请检查 $Path" }
    # 按不区分大小写的序号比较路径，避免语言区域影响。
    if (-not $full.EndsWith('.zip', [StringComparison]::OrdinalIgnoreCase)) { throw '导出文件名须以 .zip 结尾。' }
    if (Test-Path -LiteralPath $full -PathType Container) { throw "导出路径指向已有目录，请指定文件名。$full" }
    $leaf = [System.IO.Path]::GetFileNameWithoutExtension($full)
    # Windows 保留 CON、PRN、AUX、NUL、COM0 至 COM9 和 LPT0 至 LPT9。
    if ($leaf -match '^(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])$') {
        throw "文件名 $leaf 是 Windows 保留设备名，请更换名称。"
    }
    if ($full -match '[. ]$') { throw '导出路径末尾不能有句点或空格。' }
    return $full
}

function Invoke-Export {
    param([string]$PreferredLauncher, [string]$PreferredModLoader, [switch]$Unattended, [string]$OutputPath)
    if ($Unattended) { Write-Banner -Title 'RTX Remix for Minecraft - Export' -Subtitle "v$($script:APP_VERSION)" }
    $state = Get-LauncherState

    $launcher = Select-Launcher -State $state -Preferred $PreferredLauncher -Unattended:$Unattended
    if ($launcher -ne 'Prism') {
        Write-Err '仅支持导出 Prism 实例。'
        Write-Err '官方启动器用户可在目标电脑运行 install.bat，并手动复制世界。'
        return 2
    }
    if (-not $state.PrismDataDir) { throw '未找到 Prism 数据目录，无法定位要导出的实例。' }

    $instanceDir = Get-PrismInstanceDir -DataDir $state.PrismDataDir
    if (-not (Test-Path -LiteralPath $instanceDir)) {
        Write-Err "在 $instanceDir 找不到 Prism 实例，没有可导出的内容。"
        return 1
    }
    $detected = Get-DetectedState
    $loader = Select-ModLoader -Preferred $PreferredModLoader -Unattended:$Unattended -Mode Export -Launcher Prism -DetectedState $detected
    $installedLoader = Get-PrismLoader -DataDir $state.PrismDataDir
    if ($installedLoader -ne $loader) {
        Write-Err "该 Prism 实例使用 $installedLoader，无法按 $loader 导出。请先修复实例或切换加载器。"
        return 2
    }
    $mcDir = Join-Path $instanceDir '.minecraft'
    $modVer = Get-InstalledModVersion -McDir $mcDir
    if (-not $modVer) { Write-Warn '该实例不含 RTX Remix 模组 JAR，将继续导出。' }

    if (-not $OutputPath) {
        if ($Unattended) {
            Write-Err '-OutputPath is required in unattended export mode.'
            return 2
        }
        $default = Join-Path $HOME "Downloads\rtx-remix-portable-$($script:APP_VERSION).zip"
        Write-Host ''
        Write-Host -NoNewline "  导出路径（按回车使用默认值）[$($script:C_DIM)$default$($script:C_RESET)] "
        $entered = Read-Host
        $OutputPath = if ([string]::IsNullOrWhiteSpace($entered)) { $default } else { $entered }
    }
    $OutputPath = Test-PathOutputValid -Path $OutputPath
    $parent = Split-Path -Parent $OutputPath
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    if (Test-Path -LiteralPath $OutputPath) {
        if ((-not $Unattended) -and (-not (Confirm-YesNo -Prompt "是否覆盖已有文件 $OutputPath？" -DefaultNo))) {
            Write-Info '已取消。'
            return 0
        }
        Remove-Item -LiteralPath $OutputPath -Force
    }

    Write-Info '正在准备导出内容。'
    $stage = New-SessionTempPath 'export-stage'
    New-Item -ItemType Directory -Path $stage -Force | Out-Null
    $dest  = Join-Path $stage $script:PRISM_INSTANCE_NAME

    # 复制前跳过重解析点和排除项，避免把大文件或隐私数据写入临时目录。
    Copy-InstanceForExport -Source $instanceDir -Dest $dest

    $readme = @"
RTX Remix for Minecraft: portable export
Generated (UTC): $((Get-Date).ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss'))
Source instance: $modVer
Mod loader: $loader

To install on another machine:
1. Install Prism Launcher: https://prismlauncher.org
2. Extract this zip into Prism's instances/ folder, e.g.:
     Windows: %APPDATA%\PrismLauncher\instances\
     Linux  : ~/.local/share/PrismLauncher/instances/
3. Open Prism -> select '$($script:PRISM_INSTANCE_NAME)' -> Launch.

Not included (intentionally):
- servers.dat / servers.dat_old, Realms persistence, and user-name caches
  (privacy: re-add servers on the target machine).
- Worlds, screenshots, crash-reports, and .minecraft/logs (start fresh on the
  target). Other custom log/config paths are included unless removed before export.
- The libraries/, assets/, natives/ caches; Prism/Minecraft re-download these
  on first launch.
- Prism transient metadata: .mmc-auto.json, instance.cfg.bak, mmc-pack.json.bak.

Notes:
- The export includes the current remix-sdk/ and its version marker. A different
  mod version will refresh the bundled payload on the next launch.
- On ARM64 Windows (WoA), install our managed Adoptium JDK via install.bat
  before first launch. Mojang does not publish an ARM64 Windows JRE, so
  Prism's Java Wizard cannot help there.
"@
    [System.IO.File]::WriteAllText(
        (Join-Path $stage 'README.txt'),
        $readme,
        [System.Text.UTF8Encoding]::new($false))

    Write-Info "正在创建 $OutputPath ..."
    # 使用 .NET 压缩接口，绕过 Windows PowerShell 5.1 的 Compress-Archive 大小限制。
    Add-Type -AssemblyName 'System.IO.Compression.FileSystem'
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $stage, $OutputPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $false)  # 省略暂存目录本身，其子项直接放在压缩包根目录

    $size = [math]::Round((Get-Item -LiteralPath $OutputPath).Length / 1MB, 1)
    Write-Host ''
    Write-Host "  $($script:ICON_OK) $($script:C_GREEN)导出完成$($script:C_RESET) $OutputPath ($size MB)"
    return 0
}

function Copy-InstanceForExport {
    <#
      递归复制实例，跳过联接点、符号链接以及排除清单中的缓存、账号数据和游戏进度。
    #>
    param([string]$Source, [string]$Dest)
    if (-not (Test-Path -LiteralPath $Source)) { throw "Source not found: $Source" }
    $srcFull = (Resolve-Path -LiteralPath $Source).ProviderPath
    if (-not (Test-Path -LiteralPath $Dest)) { New-Item -ItemType Directory -Path $Dest -Force | Out-Null }

    $stripSet = @{}
    foreach ($p in $script:EXPORT_STRIP_PATHS) { $stripSet[$p.ToLowerInvariant()] = $true }

    function Test-StripPath([string]$rel) {
        $lr = $rel.ToLowerInvariant()
        if ($stripSet.ContainsKey($lr)) { return $true }
        foreach ($k in $stripSet.Keys) {
            if ($lr.StartsWith($k + '\')) { return $true }
        }
        return $false
    }

    $skippedReparse = 0
    $skippedByRule  = 0

    $stack = New-Object System.Collections.Stack
    $stack.Push([pscustomobject]@{ Src = $srcFull; Rel = '' })
    while ($stack.Count -gt 0) {
        $node = $stack.Pop()
        $src = $node.Src
        $rel = $node.Rel

        $attrs = [System.IO.File]::GetAttributes($src)
        # 根目录本身允许是联接点，仅跳过根目录以下的重解析点。
        if ($rel -and (($attrs -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)) {
            $skippedReparse++
            Write-Trace "Skipping reparse point: $rel"
            continue
        }

        $isDir = ($attrs -band [System.IO.FileAttributes]::Directory) -ne 0
        if ($rel -and (Test-StripPath $rel)) {
            $skippedByRule++
            Write-Trace "Stripping from export: $rel"
            continue
        }

        $dst = if ($rel) { Join-Path $Dest $rel } else { $Dest }
        if ($isDir) {
            if (-not (Test-Path -LiteralPath $dst)) { New-Item -ItemType Directory -Path $dst -Force | Out-Null }
            foreach ($child in Get-ChildItem -LiteralPath $src -Force) {
                $childRel = if ($rel) { Join-Path $rel $child.Name } else { $child.Name }
                $stack.Push([pscustomobject]@{ Src = $child.FullName; Rel = $childRel })
            }
        } else {
            Copy-Item -LiteralPath $src -Destination $dst -Force
        }
    }
    if ($skippedReparse -gt 0) { Write-Info "导出时已跳过 $skippedReparse 个重解析点。" }
    if ($skippedByRule  -gt 0) { Write-Info "导出时已排除 $skippedByRule 个临时或隐私路径。" }
}

# 主菜单。
function Show-MainMenu {
    <#
      在备用屏幕上运行主菜单，退出时恢复用户原有的控制台内容。
    #>
    $state  = Get-DetectedState
    $status = Get-InstallStatus -State $state
    $hasAnyInstall = $state.ModInstalled.Count -gt 0

    # 根据检测到的状态提示下一步操作。
    $headline = switch ($status) {
        'install'    { '尚未安装模组。请选择安装并按回车键。' }
        'upgrade'    { '检测到不同版本，可升级或选择其他安装位置。' }
        'repair'     { '检测到同名模组，可修复安装。' }
        'no-package' { '未找到模组组件，请完整解压安装包后重试。' }
        'ambiguous-package' { '同一加载器下存在多个模组组件。请将安装包解压到空文件夹后重试。' }
    }
    $noPackage = $status -in @('no-package', 'ambiguous-package')
    $header = {
        Write-Banner -Title 'RTX Remix for Minecraft 安装向导' -Subtitle "v$($script:APP_VERSION)"
        Write-DetectedStateBlock -State $state
        Write-Host ''
        if ($headline) {
            Write-Host "  $headline"
            Write-Host ''
        }
    }

    # 根据已安装的模组自动选择首项。
    $installLabel = switch ($status) {
        'upgrade' { '升级' }
        'repair'  { '修复' }
        default   { '安装' }
    }
    $installValue = switch ($status) {
        'upgrade'    { 'Upgrade' }
        'repair'     { 'Repair' }
        default      { 'Install' }
    }
    $installHint = switch ($status) {
        'install'    { '按步骤设置启动器、加载器和 Java' }
        'upgrade'    { '更新现有模组' }
        'repair'     { '重新安装当前版本' }
        'no-package' { '缺少模组文件' }
        'ambiguous-package' { '模组组件重复' }
    }
    $items = @(
        [pscustomobject]@{ Label = $installLabel; Hint = $installHint; Value = $installValue; Disabled = $noPackage }
    )
    # 升级和修复保留原启动器，另列安装入口以允许切换。
    if ($installValue -ne 'Install') {
        $kept = Get-SoleInstalledLauncher -ModInstalled $state.ModInstalled
        $switchHint = if ($state.HasPrism -and -not $state.HasMs) {
            '重装到 Prism。若要使用官方启动器，请先安装并启动一次'
        } elseif ($kept) {
            "重新选择启动器，可切换到 $(Get-OtherLauncherLabel -Launcher $kept)"
        } else {
            '重新选择启动器'
        }
        $items += [pscustomobject]@{ Label = '安装'; Hint = $switchHint; Value = 'Install'; Disabled = $noPackage }
    }
    $items += [pscustomobject]@{
        Label = '卸载'; Value = 'Uninstall'
        Hint  = if ($hasAnyInstall) { '移除已安装的模组' } else { '尚未安装模组' }
        Disabled = -not $hasAnyInstall
    }
    $items += [pscustomobject]@{
        Label = '导出'; Value = 'Export'
        Hint  = if ($state.HasPrism) {
            if ($state.ModInstalled.ContainsKey('Prism')) { '打包 Prism 实例' } else { 'Prism 实例未安装模组' }
        } else { '仅限 Prism，当前未安装' }
        Disabled = (-not $state.HasPrism) -or (-not $state.ModInstalled.ContainsKey('Prism'))
    }
    $items += [pscustomobject]@{ Label = '退出'; Hint = ''; Value = 'Quit' }

    # 使用备用屏幕缓冲区，退出后恢复用户先前的终端内容。
    [Console]::Write("$ESC[?1049h")
    try {
        return Invoke-Menu -Title '  请选择操作' -Items $items -Header $header
    } finally {
        [Console]::Write("$ESC[?1049l")
    }
}

# 脚本入口。
try {
    # 将命令行选项存入脚本作用域，供多层调用的辅助函数使用。
    if ($ProfileStore -or $ProfileId) {
        if ($Launcher -and $Launcher -eq 'Prism') {
            throw 'Prism 不接受官方启动器专用的 -ProfileStore 或 -ProfileId。'
        }
        if (-not $Launcher) { $Launcher = 'Microsoft' }
    }
    $script:Unattended     = $Unattended.IsPresent
    $script:SkipHashCheck  = $SkipHashCheck.IsPresent
    $script:ModFilesCopied = $false
    $script:HoldWindowOnExit = $false

    Initialize-Session

    if ($Unattended -and -not $MinecraftVersion) {
        Write-Err "-MinecraftVersion $($script:AVAILABLE_MINECRAFT_VERSIONS -join '|') is required with -Unattended."
        exit 2
    }
    $null = Select-MinecraftVersion -Preferred $MinecraftVersion -Unattended:$Unattended

    if (-not $Mode) {
        if ($Unattended) {
            Write-Err '-Unattended requires -Mode.'
            exit 2
        }
        if (-not (Test-InteractiveHost)) {
            Write-Err 'Non-interactive host detected (stdin is redirected).'
            Write-Err 'The interactive TUI needs a real terminal. Re-run with an explicit -Mode and -Unattended for CI/piped use.'
            exit 2
        }
        # 双击启动的控制台会在安装器返回时关闭，需保留结果供用户查看。
        $script:HoldWindowOnExit = $true
        $choice = Show-MainMenu
        if (-not $choice -or $choice -eq 'Quit') {
            $script:HoldWindowOnExit = $false
            Write-Host ''
            Write-Host "  $($script:ICON_INFO) 已退出。"
            exit 0
        }
        $Mode = $choice
    }
    if ($Launcher -eq 'Both' -and $Mode -ne 'Uninstall') {
        Write-Err '-Launcher Both is valid only with -Mode Uninstall.'
        exit 2
    }
    if ($ModLoader -and -not (Test-LoaderName $ModLoader)) {
        Write-Err "Unknown -ModLoader '$ModLoader'. Supported loaders: $((Get-LoaderDisplayNames) -join '|')."
        exit 2
    }
    if ($Unattended -and -not $ModLoader -and
        -not ($Mode -eq 'Uninstall' -and $Launcher -eq 'Both')) {
        Write-Err "-ModLoader $((Get-LoaderDisplayNames) -join '|') is required with -Unattended."
        exit 2
    }

    switch ($Mode) {
        'Install'   { $code = Invoke-InstallOrUpgrade -PreferredLauncher $Launcher -PreferredModLoader $ModLoader -Unattended:$Unattended -Mode 'Install' }
        'Upgrade'   { $code = Invoke-InstallOrUpgrade -PreferredLauncher $Launcher -PreferredModLoader $ModLoader -Unattended:$Unattended -Mode 'Upgrade' }
        'Repair'    { $code = Invoke-InstallOrUpgrade -PreferredLauncher $Launcher -PreferredModLoader $ModLoader -Unattended:$Unattended -Mode 'Repair' }
        'Uninstall' { $code = Invoke-Uninstall        -PreferredLauncher $Launcher -PreferredModLoader $ModLoader -Unattended:$Unattended -AcknowledgeDataLoss:$AcknowledgeDataLoss }
        'Export'    { $code = Invoke-Export           -PreferredLauncher $Launcher -PreferredModLoader $ModLoader -Unattended:$Unattended -OutputPath $OutputPath }
        default     { Write-Err "Unknown mode: $Mode"; $code = 2 }
    }
    # 操作函数的最后一项输出才是退出码，忽略前面的普通输出。
    $code = @($code)[-1]
    exit $code
} catch {
    # 在启动器选择提示处按 Esc 或 Q 取消不算错误。
    if ($_.Exception.Message -eq 'Cancelled by user.') {
        Write-Host ''
        Write-Host "  $($script:ICON_INFO) 已取消安装。"
        exit 0
    }
    Write-Err $_.Exception.Message
    if ($VerbosePreference -eq 'Continue') { Write-Err ($_ | Out-String) }
    if ($Mode -in 'Install', 'Upgrade', 'Repair' -and -not $script:ModFilesCopied) {
        Write-Err '未安装模组文件。'
    }
    exit 1
} finally {
    Remove-Session
    if ($script:HoldWindowOnExit) {
        # 只响应提示出现后新按下的键。
        Clear-QueuedKeys
        Write-Host ''
        Write-Host -NoNewline "  $($script:ICON_INFO) 按任意键关闭窗口。"
        $null = Read-KeyRaw
        Write-Host ''
    }
}
