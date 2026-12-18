# RTX Remix for Minecraft

## 中文安装向导

完整解压安装包，在 Windows 10 或 11 上双击 **安装包中的** `install.bat`。请使用自己的 Windows 账号运行。需要联网下载未安装的加载器和 Java。仅源码目录不包含可直接安装的模组和运行时。

1. **准备启动器。** 官方启动器用户请先[安装 Minecraft 启动器](https://www.minecraft.net/zh-hans/download)，使用拥有 Java 版的微软账号登录，启动一次目标版本，随后退出游戏与启动器。也可使用 [Prism Launcher](https://prismlauncher.org/download/windows/)。
2. **选择版本与操作。** 如果安装包提供多个游戏版本，先选择版本。然后选择「安装」「升级」或「修复」。使用方向键移动、回车确认，Esc 取消。切换加载器或启动器时请选择「安装」。
3. **选择启动器与组件。** 选择「Minecraft 官方启动器」或「使用官方启动器」。勾选 RTX Remix Renderer。材质包和展示世界可选，安装包没有携带的项目不可选。若其他配置共用同一游戏目录，材质包也会影响这些配置。
4. **选择加载器。** 选择 Fabric Loader、Forge 或 NeoForge。向导会安装或复用对应版本。无需 Fabric API，已有的 Fabric API 文件会保留。
5. **配置 Java 25。** 选择自动检测或输入本地 Java 安装目录、`java.exe` 或 `javaw.exe`。自动模式找不到对应架构的 Java 时，将在确认后下载 Eclipse Temurin。向导仅为所选配置或 Prism 实例指定 Java。
6. **确认安装目录。** 如果同时检测到经典版和微软商店版配置，先选对应的启动器。存在多个目标配置时，请按名称和路径选择。向导使用已有的 `gameDir`，无自定义目录时使用 `%APPDATA%\.minecraft`。检查预览中的版本、路径、Java 和待替换的模组，确认无误后按 Y。
7. **启动游戏。** 按提示打开启动器，选择安装完成时显示的配置名或 Prism 实例。进入世界后输入 `/rtx status` 查看状态。若系统有多个显卡，遇到黑屏时请为预览中 Java 目录里的 `javaw.exe` 选择 Windows 图形设置的「高性能」。

Windows x64 设备需要 x64 版 Java，Windows ARM64 设备需要 ARM64 版 Java。安装包必须包含与主机架构一致的运行时。建议使用 GeForce RTX 30 系列或更新显卡、616.92 或更新驱动、16 GB 系统内存，并预留至少 5 GB 磁盘空间。

官方启动器的配置备份在原配置文件旁，扩展名为 `.bak`。如需手动恢复，请先退出游戏和启动器，备份当前配置，再将备份复制回原文件。模组安装失败时，向导会尝试恢复启动器配置。单独下载的运行环境和加载器文件可能仍留在磁盘上。

## Notice

This is a beta. The mod began as a technology showcase and was tuned against
one showcase world, built for this project by BlockWorks
(<https://www.blockworks.uk/>), so the places that world visits are where it
looks and runs best. It ships with known issues, tracked at
<https://github.com/obsidianplusplus/rtx-remix-minecraft/issues>, and there are
bugs yet to be found. It has had limited testing alongside other
mods, and blocks, mobs, dimensions, and
situations the showcase never reaches have had less care. When something
breaks, report it (see below); that is how it gets fixed.

## What Is In This Archive

Multi-version bundles stage each loader under `components\<version>\<loader>\`.
The textures, world, and available runtime architectures depend on the release.
The installer disables any optional content missing from your download.

| File or folder | What it is |
|---|---|
| `install.bat` | The installer. This is the one to run |
| `installer.ps1` | The installer itself. `install.bat` is a thin wrapper around it |
| `project-state.json` | The release's loader, version, and artifact catalog, consumed by the installer |
| `README.md` | This file |
| `INSTALLER_REFERENCE.md` | The installer modes, every flag, headless and CI use, and what the installer verifies before it downloads anything. |
| `components\fabric\` | The verified Fabric loader component; the installer consumes it, so do not copy it directly into `mods\` |
| `components\forge\` | The verified Forge loader component; the installer consumes it, so do not copy it directly into `mods\` |
| `components\neoforge\` | The verified NeoForge loader component; the installer consumes it, so do not copy it directly into `mods\` |
| `runtime\` | Shared win64 and ARM64 runtime components; the installer embeds only the host architecture in the selected loader JAR |
| `resourcepacks\` | RTX Remix Materials, the texture pack, one ZIP. The installer copies it as it is, and Minecraft loads it without unpacking |
| `saves\` | RTX Remix Showcase World, one ZIP. The installer unpacks it into the game's `saves\NVIDIA RTX Demo\` |
| `migrate_resource_packs.ps1` | Migrates legacy baseline packs and resource-pack ordering |
| `LICENSE`, `NOTICE` | The project's Apache License 2.0 and its attribution notices |
| `THIRD_PARTY_NOTICES.md`, `packaging\licenses\` | The third-party components the mod JAR carries, chiefly the RTX Remix runtime, and their license texts |

Published standalone mod files use
`rtx-remix-renderer-<mod-version>-mc<minecraft-version>-<loader>.jar` and carry
both native architectures. Local `package -Parch=<architecture>` builds append
the architecture after the loader. The installer assembles
only the host architecture from the loader and runtime components, then puts
that file in the launcher's `mods` folder under the stable loader-specific name
declared by `project-state.json`.
`/rtx status` identifies the running build for bug reports.

The installer reads `project-state.json` beside itself in a release bundle (or
at the repository root when run from `packaging\`). It requires schema
`multi-version/v1`; its keyed `versions` catalog owns Minecraft targets and
each target's keyed `loaders` catalog owns display names, versions, artifacts,
installed names, built-in resource packs, Gradle metadata, and Prism
components. Loader-specific Microsoft setup remains
provider code in `installer.ps1`. A missing or invalid manifest, target, or
provider declaration is a packaging error and stops before installation.

`INSTALLER_REFERENCE.md` covers the rest: the modes, every flag, headless and
CI use, and what the installer verifies before it downloads anything. To add
the mod, pack, or world to an existing Fabric, Forge, or NeoForge instance instead, see
<https://github.com/obsidianplusplus/rtx-remix-minecraft/blob/main/docs/PLAYING.md#installing-without-the-installer>.

## First Launch

The first launch of a new version is slower than usual. The mod unpacks the
runtime into the game folder before the game window appears, which can look
like the game has frozen, especially on a hard drive. It happens once per
version.

The RTX Remix runtime also opens its First Use Guide over the title screen at
each launch, until you choose **Never Show This Again** in it. While the guide
is open, Minecraft receives no keyboard or mouse input, so the title screen
ignores clicks. Close the guide, or press Alt+X, to continue.

The guide also asks whether RTX Remix may send NVIDIA basic session information
and crash reports. Both boxes start checked, and closing the guide keeps them as
they are. The mod itself collects no data. You can change both later in the
Permissions tab of the RTX Remix Graphics Settings menu. What is sent is listed
at
<https://github.com/obsidianplusplus/rtx-remix-minecraft/blob/main/docs/PLAYING.md#crash-reports-and-privacy>.

Once you are in a world, the renderer compiles shaders and draws nothing until
it finishes. A dark, flat, or half-built scene right after is expected. Let it
settle before judging the picture.

RTX Remix Materials is the look the renderer was made for. Without it, the
baseline PBR textures inside the mod JAR give vanilla's textures simpler
materials. Packs you turn on above RTX Remix Materials override it, and every
pack overrides the built-in baseline.

## Check It Worked

Type `/rtx status` in chat. Check these two lines:

```text
  Renderer Initialized: true
  SDK Available: true
```

Both `true` means the renderer is initialized and the SDK was found. The same
status output reports `Enabled (master)`, which says whether RTX rendering is
enabled. For a direct comparison, type `/rtx off`, look around, then `/rtx on`.

## Updating

Download the new installer bundle,
`rtx-remix-renderer-<version>-installer.zip`, from
<https://github.com/obsidianplusplus/rtx-remix-minecraft/releases>,
extract it, and run `install.bat` again. It
preselects Upgrade and replaces the mod and its supporting files in the
launcher that already has them. Launcher, Minecraft, and other options are
preserved, including the installed loader when it is unambiguous. To switch
launcher or loader instead, choose Install.

Installing the mod also removes an old generated `RtxRemix-LabPBR` pack
identified by its metadata and texture inventory, leaving other packs alone.
In an existing `options.txt`, it changes only `resourcePacks`: vanilla first,
the selected loader's built-in resources next, then user packs in their
existing order, without the retired baseline entry. Missing options files are
not created for that.

With RTX Remix Materials ticked, an installed copy,
`resourcepacks\RTX-Remix-Materials-<version>.zip`, is replaced with the
archive's, and its `resourcePacks` entry is renamed in place, so it stays on or
off as you left it. A new pack is turned on just above the selected loader's
built-in resources, below your own packs. That is the one case where the
installer creates a missing `options.txt`, holding only the game version and
the pack list.

The installer never replaces or changes `saves\NVIDIA RTX Demo`, since it may
hold your progress. For a fresh copy of the showcase world, rename or delete
that folder and run the installer again with the world ticked.

The runtime under `remix-sdk\` and the baseline `rtx.conf` belong to the mod
and are replaced on the first launch after an upgrade, so edits to either do
not survive it. A missing `remix-sdk\` or `remix-sdk\d3d9.dll` triggers full
re-extraction on the next launch, even with a matching version marker.
A missing `rtx.conf` is also restored on the next launch.

The lighting profiles under `rtx-remix\mods\minecraft-logic\` belong to you.
An upgrade adds profiles you do not have and updates a profile you never
changed to the new default, but never writes over one you edited, so tuning
survives. To take the shipped version of an edited profile, delete that file
and relaunch. Missing shipped files are restored even when
`.rtx-remix-version` matches. Deleting the marker forces full re-extraction of
the runtime and `rtx.conf`, but still never overwrites edited profiles.

## Uninstall

Run `install.bat` and choose **Uninstall**. It removes the mod files and then
offers to remove the Java, the Prism portable, and the Prism instance it
installed for you, listing only the ones that are actually on disk.

Everything is under the game folder, which is:

- Prism, when the installer downloaded a portable copy:
  `%LOCALAPPDATA%\RtxRemixMinecraft\PrismLauncher\instances\NVIDIA RTX Remix for Minecraft\.minecraft\`
- Prism, when you already had it: the same
  `instances\NVIDIA RTX Remix for Minecraft\.minecraft\` path under your own
  Prism data folder, usually `%APPDATA%\PrismLauncher\`, or the folder of a
  portable copy
- Microsoft launcher: the selected profile’s `gameDir` or, by default, `%APPDATA%\.minecraft\`

The automated uninstall removes these:

- `mods\rtx-remix-renderer-*.jar`
- `remix-sdk\`
- `rtx.conf`
- `.rtx-remix-version`
- the legacy `textures\water_normals_flipbook.dds`, if an earlier release left
  it behind, and `textures\overcast_thunderstorm_bc6u.dds`
- `resourcepacks\RTX-Remix-Materials-<version>.zip`, RTX Remix Materials, and
  its entry in the `resourcePacks:` line of `options.txt`
- `resourcepacks\RtxRemix-LabPBR\`, if left by an earlier version

The installer leaves any existing Fabric API JAR untouched.

Basic uninstall leaves these behind, because they are yours or they are part
of a world. Delete them by hand if you want the folder clean:

- `saves\NVIDIA RTX Demo\`, the showcase world, which may hold your progress.
  The uninstall says where it is
- `rtx-remix\`, which holds the lighting profiles and anything you edited
- `config\rtxremix.json`, the settings you changed in the mod's settings screen
- `camera-paths\`, your camera recordings
- `benchmark\`, results from `/rtx benchmark`
- `remix-sdk.old-*\`, a previous runtime that was still locked when it was
  replaced. The mod deletes these itself on a later launch
- `saves\<world>\rtx-remix\` and `saves\<world>\data\rtx_remix_zones.dat`,
  which are lighting content belonging to that world

The optional Prism instance or portable cleanup deletes everything inside
those directories, including worlds and the files listed above.

If an earlier installer enabled `RtxRemix-LabPBR` in Prism, remove its entry
from the `resourcePacks:` line in `options.txt`, or delete the whole instance
if you are wiping it anyway.

## Troubleshooting The Installer

| Symptom | What to do |
|---|---|
| The installer says it is running as another account, not as the one signed in to this desktop | It was started with another account's rights, such as an administrator's through Run as administrator, and would install into that account's folders. Close that window and start `install.bat` by double-clicking it |
| `The installer is running as administrator and cannot tell which account is signed in to this desktop.` | Start `install.bat` by double-clicking it. If Windows starts every program as administrator, run the `runas /trustlevel:0x20000` command the installer prints, in Command Prompt |
| `More than one mod JAR is in` the `mods` folder, and Install is greyed out | A newer download was extracted over an older one. Extract the download into an empty folder and run `install.bat` from there |
| Windows SmartScreen warns about the Prism Launcher download | Prism Launcher is open-source and is not signed by Microsoft. Choose More info, then Run anyway. You can also install it yourself from <https://prismlauncher.org>, start it once, then re-run `install.bat`, which detects it |
| The installer does not find your Prism Launcher, such as a portable copy | At the launcher question, choose Use a Prism I already have and enter the folder holding `prismlauncher.exe`. Later runs remember that Prism. A headless run takes `-PrismDataDir` instead |
| The Prism download fails | Check the firewall and retry. The installer asks GitHub for the newest Prism release, and a shared network address can hit GitHub's anonymous rate limit. If GitHub reports a rate limit, wait before retrying |
| `Download failed after 3 attempts from` followed by an Adoptium URL and the error details | The Adoptium API at `api.adoptium.net` has to be reachable. Check the firewall and re-run |
| `Failed to extract JDK 25 archive:` followed by the error details | Check free disk space and the permissions on your temporary folder, then re-run the installer to download and extract a fresh archive |
| The Fabric Loader installer download fails | This applies only to Fabric. `maven.fabricmc.net` has to be reachable. Check the firewall and re-run |
| The installer refuses to choose a launcher | Both Prism and the Microsoft launcher are installed and the run was headless. Pass `-Launcher Prism` or `-Launcher Microsoft` |
| An unattended run says that `-MinecraftVersion` is required | Pass a version carried by the bundle, for example `-MinecraftVersion 1.21.1` |
| `Install RTX Remix Renderer first` | RTX Remix Renderer was unticked, and the launcher has no RTX Remix game folder for the pack and the world to go into. Run the installer again with the mod ticked |
| The RTX Remix Materials step says `Could not place` or `Could not remove the older` | Minecraft holds its resource packs open while it runs. Close it and run the installer again |
| `Could not unpack the RTX Remix Showcase World` | Nothing of the world was left in `saves\`. Check the free space on that drive, or download the installer bundle again if the zip is damaged |
| `Could not move the RTX Remix Showcase World` | Windows or antivirus software was still scanning the unpacked files. Nothing of the world was left in `saves\`. Run the installer again |
| An unattended run says that `-ModLoader` is required | Pass the loader explicitly, for example `-ModLoader Fabric`, `-ModLoader Forge`, or `-ModLoader NeoForge` |

Problems inside the game rather than inside the installer, such as a black
screen or a flat-looking world, are covered by the player guide at
<https://github.com/obsidianplusplus/rtx-remix-minecraft/blob/main/docs/PLAYING.md#troubleshooting>.
One case worth checking first: with other mods installed, a crash,
a black screen, or wrong rendering is most often a conflict with a mod that
changes rendering or chunk loading. Remove the other mods and try again, and
say which mod was involved in your report.

## Reporting A Bug

Open an issue at <https://github.com/obsidianplusplus/rtx-remix-minecraft/issues>
for anything about the mod: what
is in the world and how it looks, the settings screen, `/rtx` commands and
keys, lighting profiles, the installer, and crashes. Denoiser, DLSS, or
frame-generation artifacts, Remix's own menus (Alt+X and RTX Remix Graphics
Settings), and anything that also happens in another RTX Remix game belong to
the runtime. Report those at
<https://github.com/NVIDIAGameWorks/rtx-remix/issues/new?template=runtime_bug_report.yml>,
say you are playing RTX Remix for Minecraft, and give the `DXVK_Remix:` line
from the top of `rtx-remix\logs\remix-dxvk.log` as the version. If you are not
sure which it is, report it on this project and it will be moved.

Rendering problems are hard to act on without specifics, so include all of
the following:

1. The mod file name, from the `mods\` folder. It identifies the exact build.
2. Which mod loader you selected: Fabric, Forge, or NeoForge.
3. Which launcher you used, Prism or Microsoft.
4. Your GPU and driver version, from the NVIDIA app or `nvidia-smi`.
5. Whether a laptop display is driven by the built-in graphics chip, from
   Windows Settings, Display, Graphics.
6. Your Windows architecture. Run `systeminfo | findstr "System Type"`, which
   reports `x64-based PC` or `ARM64-based PC`.
7. Which resource packs are on, from Options, Resource Packs.
8. The output of `/rtx status`.
9. `logs\latest.log` and `rtx-remix\logs\remix-dxvk.log` from the game
   folder, attached rather than pasted.
10. For a crash, a zip of whatever the game folder has of `crash-reports\`,
   `crash\crash_report_*.txt`, and `hs_err_pid*.log`. Leave out the `.dmp`
   files in `crash\`. Those from version 0.1.0 can contain your Minecraft
   sign-in token, and so can full-detail dumps, which are opt-in for testing.
11. A screenshot of the problem. `F2` saves one to the `screenshots\` folder.
12. For a visual bug, a matching pair: take the shot, type `/rtx off`, take a
    second shot from the same spot, then `/rtx on`.

The full guides, covering the settings screen, the commands, camera paths, and
how to give a map its own lighting, live with the project's source at
<https://github.com/obsidianplusplus/rtx-remix-minecraft>.

## License

The mod is licensed under the Apache License, Version 2.0; see `LICENSE` and
`NOTICE`. The mod JAR also carries the RTX Remix runtime, whose third-party and
NVIDIA components are listed, with their license terms, in
`THIRD_PARTY_NOTICES.md`.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR
MICROSOFT. Minecraft is a trademark of Mojang Synergies AB.

NVIDIA, GeForce, and RTX are trademarks and/or registered trademarks of NVIDIA
Corporation in the U.S. and other countries.
