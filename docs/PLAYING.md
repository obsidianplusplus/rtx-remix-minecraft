# Playing

**English** · [简体中文](PLAYING.zh-CN.md)

This guide takes you from a downloaded archive to a path-traced world. It is
written for players. You do not need development tools, and you do not need to
install Java, a mod loader, or the RTX Remix runtime yourself.

## What You Need

- Windows 10 or 11, x64 or ARM64.
- A [supported Minecraft Java Edition version](WINDOWS.md) on a Microsoft account that owns the game.
- A GeForce RTX 30-series or newer GPU with NVIDIA driver 616.92 or newer.
- About 5 GB of free disk space while installing, for the downloaded archive,
  the game, Java, and the unpacked runtime. About 3 GB stays in use afterwards.
- An internet connection while the installer runs.
- 16 GB of system memory is recommended.

The installer sets up Java 25, your choice of Fabric Loader, Forge, or
NeoForge, and the RTX Remix runtime. Fabric API is unnecessary for this mod.
The installer leaves any existing Fabric API files in place.
The official launcher, Prism and manual installations all use **Java 25**.
Check the [9 game versions and 19 loader combinations](WINDOWS.md#game-versions-and-loaders)
before choosing your installation.

## Before You Start

This is a beta. The mod began as a technology showcase and was tuned against
one showcase world, built for this project by
[BlockWorks](https://www.blockworks.uk/), so the places that world visits are
where it looks and runs best. It ships with
[known issues](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues),
and there are bugs yet to be found. Two things to know before a long session:

- **Other mods.** It has had limited testing alongside other mods, and mods
  that change rendering or chunk loading are likely to conflict with it.
- **Scope.** Compatibility varies by [game and loader](WINDOWS.md). Blocks, mobs,
  dimensions, and situations the showcase never reaches have had less care,
  and some will look wrong or run slowly.

For **Minecraft 26.4.1**, start with a separate test world. The three loader
builds are in beta. Review [what is included](WINDOWS.md#minecraft-2641-beta)
before moving an existing setup. If something breaks, [report it](#reporting-a-bug).

## Download

Download the matching Windows installer from this repository's
[Releases page](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases) or follow the
[build guide](GETTING_STARTED.md) to create the ZIP locally.
Extract the full archive before running the installer.
A full release includes the mod, the RTX Remix Materials
texture pack, the RTX Remix Showcase World, and a guided installer. If a
bundle omits the optional pack or world, those choices are unavailable.
Use the standalone release files for
[manual installation](#installing-without-the-installer).

## Which Launcher

The installer supports the official Minecraft Launcher and Prism Launcher.
Choose where you want to keep your worlds and settings.

**Prism Launcher** is a free launcher built for modded Minecraft. The installer
uses your existing Prism, or downloads its own portable copy if you have none,
and creates a separate instance for the mod, so your existing game, worlds, and
settings are untouched. Worlds you create in that instance are separate from
the worlds in your normal launcher. If the installer does not find your Prism,
such as a portable copy, choose **Use a Prism I already have** and enter the
folder holding `prismlauncher.exe`; later runs remember it.

**The Microsoft launcher** is the official Minecraft Launcher. Start the
target Minecraft version once and then exit both the game and launcher.
The installer can reuse a matching profile and its custom game directory
or create a new profile. Profiles without a custom directory share
`%APPDATA%\.minecraft`, including worlds, mods and resource packs.

Either launcher uses the Microsoft account that owns your copy of the game.

## Install

1. Extract the whole archive to a folder. Running the installer from inside the
   zip file does not work.
2. Double-click `install.bat`. Do not right-click and run it as administrator.
   The installer writes to your own user folders, so it refuses to run as
   administrator under another account.
3. Select the Minecraft version if prompted. Use the arrow keys and Enter
   to choose Install, Upgrade, or Repair. Choose Install to switch launchers
   or loaders. Esc cancels the wizard.
4. Choose the launcher and select RTX Remix Renderer. Select RTX Remix
   Materials and RTX Remix Showcase World if available. The installer
   enables the pack for all profiles sharing that game directory. You can
   turn it off in Options, Resource Packs. An existing world under
   `saves\NVIDIA RTX Demo` is kept.
5. Choose Fabric Loader, Forge, or NeoForge. Use automatic Java 25 detection
   or enter the path to a local Java installation, `java.exe` or `javaw.exe`.
   Automatic mode offers to download Eclipse Temurin if needed. Match the
   Java architecture to Windows (x64 or ARM64).
6. For the official launcher, choose the classic or Microsoft Store profile
   file if both exist. If several profiles match, select one by name and
   directory. Check the preview for the game version, loader, Java, game
   directory and files to replace. Press Y to confirm.
7. Open the launcher. For a downloaded portable copy of Prism, run
   `prismlauncher.exe` in
   `%LOCALAPPDATA%\RtxRemixMinecraft\PrismLauncher\`, the path the installer
   prints when it finishes. Sign in to your Microsoft account if you have not
   already. In Prism this is Accounts, then Manage Accounts, then Add
   Microsoft.
8. Start the profile or Prism instance shown when the installation finished.
   An existing official launcher profile keeps its name.
9. Create a single-player test world. If you installed a compatible copy of
   the showcase world, you can also choose **NVIDIA RTX Demo**.

### Installing Without The Installer

For an existing modded instance, set the game to Java 25 and choose the
standalone universal JAR matching your Minecraft version and loader on the
[Releases page](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases).
The component JARs inside the installer bundle require assembly by the wizard.

Install one of the following loaders for your exact game version.

| Minecraft | Fabric Loader | Forge | NeoForge |
| --- | --- | --- | --- |
| 1.20.1 | 0.20.1 | 47.4.29 | Unavailable |
| 1.20.3 | 0.20.1 | Unavailable | Unavailable |
| 1.20.4 | 0.20.1 | Unavailable | Unavailable |
| 1.20.5 | 0.20.1 | No release | 20.5.21-beta |
| 1.20.6 | 0.20.1 | 50.2.15 | 20.6.144 |
| 1.21 | 0.20.1 | 51.0.33 | 21.0.167 |
| 1.21.1 | 0.20.1 | 52.1.20 | 21.1.265 |
| 1.21.4 | 0.20.1 | Unavailable | Unavailable |
| 26.4.1 (beta) | 0.20.1 | 68.0.0 | 26.4.1.0-beta |

Fabric Loader alone is sufficient. Mods whose models rely exclusively on the
Fabric Renderer API may render incorrectly in RTX Remix.

1. Copy the selected loader's universal JAR from the release
   into the instance's `mods\` folder.
   It carries both native architectures plus the runtime textures and unpacks
   the architecture this machine needs into the game folder on first launch.
2. If compatible, copy the optional RTX Remix Materials pack,
   `RTX-Remix-Materials-<version>.zip`, into the
   instance's `resourcepacks\` folder without extracting it, start the game,
   and turn it on in Options, Resource Packs.
3. If compatible, extract the optional showcase world, `RTX-Remix-Showcase-World-<version>.zip`,
   into the instance's `saves\` folder, so that `saves\` holds the
   `NVIDIA RTX Demo` folder.
4. For 26.4.1, keep the launcher's JVM defaults or your existing settings.
   The official launcher wizard preserves these. For the listed 1.20.x and
   1.21.x targets, the optional 2 GB heap and G1GC arguments appear under
   `RECOMMENDED_JVM_ARGS` in [`packaging/installer.ps1`](../packaging/installer.ps1).

Upgrade, Repair, and Uninstall do not know about a manual install. To update,
replace the JAR and the pack. To remove the mod, delete the JAR and the files
it unpacked, which [packaging/INSTALL.md](../packaging/INSTALL.md#uninstall)
lists.

## First Launch

The first launch of a new version is slower than usual. The mod unpacks the
runtime into the game folder before the game window appears, which can look
like the game has frozen, especially on a hard drive. It happens once per
version.

Once you are in a world, the renderer compiles shaders and draws nothing until
it finishes. A dark, flat, or half-built scene right after is expected. Let it
settle before judging the picture.

On 1.21.1, the mod includes baseline PBR textures. RTX Remix Materials
overrides these, and packs higher in the list take priority. The 26.4.1 beta
uses the current game atlas and compatible resource packs. It omits the old
baseline textures.

## Check It Worked

Type `/rtx status` in chat. Compare the picture with `/rtx off` and `/rtx on`.

**26.4.1 beta.** The single-line Chinese report starts with `RTX Remix 26.4.1`.
After initialization it lists chunks (`区块`), terrain pages (`地形页`),
entity draws (`实体绘制`) and path-traced frames with terrain (`含地形的光追帧`). Check the
last count twice to see whether new frames are being submitted. The picture
stays vanilla until the first terrain pages are ready.

On Windows, Default selects OpenGL. Manually selecting Vulkan keeps vanilla
rendering. To enable RTX, choose Default or OpenGL and restart Minecraft.
Launchers with a game arguments field can also use `--graphicsBackend OPENGL`
there. Do not put it in JVM arguments. After an initialization failure,
address the reported cause and restart the game.

**1.21.1.** The Chinese status report should include these lines.

```text
  渲染器：已初始化
  SDK：可用
```

These mean the renderer initialized and the SDK is available. The `总开关`
line tells you whether RTX rendering is enabled. F8 also toggles path
tracing on this version.

## Settings

The following menu and hotkey instructions describe 1.21.1. The 26.4.1
beta opens native graphics settings with `/rtx settings`. Alt+X toggles the
developer menu. The mod's settings screen, F8 toggle and camera path
commands are unavailable on this version.

The mod's own settings screen is in **Options**, then **RTX Remix Settings...**.
Its pages cover distance and framerate, sky and clouds, lighting, and
materials. The renderer's quality tier lives in Remix's own Graphics Settings
menu, which the **RTX Remix Graphics Settings** button on that screen opens.
See [Settings](SETTINGS.md) for how personal changes and map lighting fit
together.

**Alt+X** opens something different: the RTX Remix runtime's own developer
menu, aimed at people tuning the renderer itself. Anything you change there is
saved by Remix and overrides the mod's settings until you undo it. The
**RTX Remix Graphics Settings** button opens the runtime's simpler menu the
same way. While either is open the game receives no keyboard or mouse input,
Escape included; close the menu with its own close button, or press Alt+X
again, to carry on playing. The runtime's First Use Guide opens at each launch
until you choose **Never Show This Again** in it. It holds input the same way,
so the title screen ignores clicks until you close the guide or press Alt+X.

## Multiplayer

The 26.4.1 beta handles its four commands locally. It has no Copper Beacon
registration or zone editing commands. The following examples apply to 1.21.1.

Path tracing runs entirely on your own machine, and the `/rtx` commands and
keys change only what you see. The Copper Beacon is a real block, though: to
place one on a server, the server needs the mod installed as well. On a server:

- Zones you define with `/rtx zone` apply to your own client for that session
  only. In single-player they are saved into the world.
- The chunk pacing that keeps single-player frames steady while the world loads
  applies only to single-player, so frame times on a server can be less even.
- Multiplayer has had less testing than single-player.

## Crash Reports And Privacy

The mod itself collects no data. The RTX Remix runtime it carries can send
diagnostic data to NVIDIA, and its First Use Guide asks about it with two
checkboxes, both on by default:

- **Basic session and system information**, collected each time RTX Remix
  launches: the mod's name, version, and build, the Minecraft version and mod
  loader, the Remix version, your GPU model and driver, the Windows version,
  the amount of memory, and session configuration flags.
- **Technical crash information**, sent when RTX Remix crashes: the same system
  information plus the crash type and the GPU's diagnostic state. A crash report
  carries a memory snapshot of the crashed process and the runtime's
  `remix-dxvk.log`.

Closing the guide keeps the boxes as they are, so uncheck either one there to
turn it off. On versions with the **RTX Remix Graphics Settings** menu,
you can also change both in its Permissions tab.

Crash data waits under `rtx-remix\logs\.sentry-native\` in the game folder
until it is sent, and is deleted after a successful upload. With technical crash
information unchecked, RTX Remix still records a crash there but sends nothing:
the next launch asks whether to send that report, and deletes it if you decline.
NVIDIA uses the data
to find and fix problems and to decide what to work on, under the
[NVIDIA Privacy Policy](https://www.nvidia.com/en-us/about-nvidia/privacy-policy/).
The runtime's
[crash reporting documentation](https://github.com/NVIDIAGameWorks/dxvk-remix/blob/main/documentation/SentryCrashReporting.md)
has the details.

## Troubleshooting

| Symptom | What to do |
|---|---|
| The scene is dark, flat, or half-built on first entering a world | Wait for shader compilation to settle before judging the picture. |
| The first launch looks frozen before the window appears | The runtime may be unpacking after an install, update, or runtime restore. Hard drives take longer than SSDs. |
| 26.4.1 shows vanilla graphics after `/rtx on` | Check `/rtx status` for a backend or initialization error. Restore OpenGL, restart and check `logs\latest.log`. If initialization succeeded, check whether the terrain page count increases. |
| Blocks look flat or plastic, like paper cutouts | Check that RTX Remix Materials is on in Options, Resource Packs; run `install.bat` again with it ticked to add it. Then disable other resource packs to check whether one overrides its textures or sidecars. |
| The game closes during startup, and `latest.log` says `NVIDIA driver is below the minimum supported by RTX Remix; closing Minecraft` | Update your NVIDIA driver from the NVIDIA app or <https://www.nvidia.com/en-us/drivers/>, then relaunch. The mod closes Minecraft when the driver is too old for the runtime. |
| `/rtx status` reports `渲染器：未初始化` | Look for `Failed to initialize RTX Remix renderer` in `logs\latest.log` and read the error that follows. If it names a conf file, check that file. Include the logs when reporting the failure. |
| On a laptop: the game runs but looks like ordinary Minecraft, or is extremely slow | The display is being driven by the built-in graphics chip. In Windows Settings, Display, Graphics, add `javaw.exe` and set it to High performance, then relaunch. |
| Windows SmartScreen warns about the Prism Launcher download | Prism Launcher is open-source and is not signed by Microsoft. Choose More info, then Run anyway. You can also install it yourself from <https://prismlauncher.org>, start Prism once, then re-run `install.bat`, which detects it. |
| The installer does not find your Prism Launcher, such as a portable copy | At the launcher question, choose Use a Prism I already have and enter the folder holding `prismlauncher.exe`. Later runs remember that Prism. |
| Very choppy at a high render distance | Lower Minecraft's render distance. On 1.21.1 you can also pick a lower tier in Options, RTX Remix Settings, RTX Remix Graphics Settings. |
| The game will not start at all | Launch the profile or instance shown by the installer. Check the Minecraft version and loader against the table above and confirm the profile uses Java 25 for your Windows architecture. |
| A crash, a black screen, or wrong rendering with other mods installed | Remove the other mods and try again. Mods that change rendering or chunk loading are the likely conflict. If one mod turns out to be the cause, say which in your report. |

If none of that helps, the log is the next thing to look at. It is at
`logs\latest.log` inside the game folder:

- Prism, when the installer downloaded a portable copy:
  `%LOCALAPPDATA%\RtxRemixMinecraft\PrismLauncher\instances\NVIDIA RTX Remix for Minecraft\.minecraft\logs\latest.log`
- Prism, when you already had it: under your own Prism data folder, usually
  `%APPDATA%\PrismLauncher\instances\NVIDIA RTX Remix for Minecraft\.minecraft\logs\latest.log`,
  or the same path under the folder of a portable copy
- Official launcher, in the selected profile's game directory under
  `logs\latest.log`. The default path is `%APPDATA%\.minecraft\logs\latest.log`.

Paste either path into the File Explorer address bar to open the folder.

## Reporting a Bug

Open an issue on the project's
[issue tracker](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues)
for anything about the mod: what
is in the world and how it looks, the settings screen, `/rtx` commands and
keys, lighting profiles, the installer, and crashes. Denoiser, DLSS, or
frame-generation artifacts, Remix's own menus (Alt+X and RTX Remix Graphics
Settings), and anything that also happens in another RTX Remix game belong to
the runtime. Report those on the
[RTX Remix tracker](https://github.com/NVIDIAGameWorks/rtx-remix/issues/new?template=runtime_bug_report.yml),
say you are playing RTX Remix for Minecraft, and give the `DXVK_Remix:` line
from the top of `rtx-remix\logs\remix-dxvk.log` as the version. If you are not
sure which it is, report it here with the runtime version.

Rendering problems are hard to act on without specifics, so include all of the
following:

| What to include | Where to find it |
|---|---|
| The mod file name | The `mods\` folder in the game directory. The name ends in a build stamp, which identifies the exact build. |
| The selected loader | Fabric, Forge, or NeoForge. |
| Which launcher you used | Prism or Microsoft. |
| Your GPU and driver version | The NVIDIA app, or `nvidia-smi` in a Command Prompt. |
| Whether a laptop display is driven by the built-in graphics chip | Windows Settings, Display, Graphics. |
| Your Windows architecture | Run `systeminfo \| findstr "System Type"`. It reports `x64-based PC` or `ARM64-based PC`. |
| Which resource packs are on | Options, Resource Packs. Material bugs depend on this. |
| The output of `/rtx status` | Type it in chat and copy the lines. |
| `latest.log` and `remix-dxvk.log` | `latest.log` is at the paths above, and `remix-dxvk.log` is in `rtx-remix\logs\` in the same game folder. Attach the files rather than pasting part of them. |
| For a crash, the crash files | Copy `rtx-remix\logs\remix-dxvk.log` before you start the game again, because the next launch replaces it. Its `Sentry session id` line finds the report RTX Remix sent, if crash reporting is on. Then zip whatever the game folder has of `crash-reports\`, `hs_err_pid*.log`, and `crash\crash_report_*.txt`, and attach the zip with the logs. Leave out the `.dmp` files in `crash\`. Those from version 0.1.0 can contain your Minecraft sign-in token, and so can full-detail dumps, which are opt-in for testing. |
| A screenshot of the problem | F2 saves one to the `screenshots\` folder. |
| For a visual bug, a matching pair | Take the shot, type `/rtx off`, take a second shot from the same spot, then `/rtx on`. The pair shows what changed. |

## Updating

Download the new installer bundle, extract it, and run `install.bat` again. It
preselects Upgrade, which updates the launcher that already has the mod; choose
Install to use the other launcher. Your worlds, settings, and any lighting
profiles you have edited are kept, profiles you never changed take the new
release's defaults, and profiles added by the new release are placed beside
them. With RTX Remix Materials ticked, an installed copy is replaced with the
release's and stays on or off as you left it. The showcase world is never
replaced, since it may hold your progress: for a fresh copy, rename or delete
`saves\NVIDIA RTX Demo` and run the installer again with the world ticked.
To restore a shipped profile's default, delete that profile file and relaunch.
Missing shipped files under `rtx-remix\` and a missing `rtx.conf` return on
the next launch even when `.rtx-remix-version` matches. Edited profiles are
never overwritten. Deleting `remix-sdk\` or its
`d3d9.dll` also triggers recovery on the next launch. Deleting
`.rtx-remix-version` forces full re-extraction of the runtime and `rtx.conf`,
but still preserves existing profiles.

## Uninstalling

Run `install.bat` and choose Uninstall. It removes the selected loader's
mod, the runtime, RTX Remix Materials, and `rtx.conf`. Basic uninstall
leaves other mods, including any Fabric API JAR, in place. The installer
offers to remove the Java, the Prism portable, and the Prism instance it
installed for you. Basic uninstall leaves your worlds alone, the showcase
world included, along with any lighting profiles you authored under
`rtx-remix\`. The optional Prism instance or portable cleanup deletes
everything inside those directories, including worlds and authored profiles.
The full manual file list is in
[packaging/INSTALL.md](../packaging/INSTALL.md).

## Going Further

| You want to | Read |
|---|---|
| Configure the renderer | [Settings](SETTINGS.md) |
| Look up a command, a key, or a mod-added block | [In-Game Guide](IN_GAME_GUIDE.md) |
| Record and replay a camera flythrough | [Camera Paths](CAMERA_PATHS.md) |
| Give your own map its own lighting | [Gameplay-driven profiles](../packaging/rtx-remix/mods/minecraft-logic/README.md) |
| Make a texture pack that this renderer understands | [Resource Packs](RESOURCE_PACKS.md) |
