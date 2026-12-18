# RTX Remix for Minecraft

**English** · [简体中文](README.zh-CN.md)

Play Minecraft Java Edition with real-time path tracing on a
GeForce RTX GPU, powered by NVIDIA RTX Remix.

[Windows installation and version table](docs/WINDOWS.md) · [Windows 中文安装指南](docs/WINDOWS_ZH.md) · [Playing](docs/PLAYING.md)

**Minecraft 26.4.1 beta** is available as a build target for Fabric Loader
0.20.1, Forge 68.0.0 and NeoForge 26.4.1.0-beta. All use Java 25. On Windows,
Default selects OpenGL. Explicit Vulkan keeps vanilla rendering. Switch back
to Default or OpenGL and restart for RTX. Use `/rtx status`, `/rtx off` and
`/rtx on` in chat. Use `/rtx settings` for native graphics settings. See [beta limits](docs/WINDOWS.md#minecraft-2641-beta)
before choosing a version.

## How this edition differs from NVIDIA's repository

This independent edition builds on NVIDIA RTX Remix for Minecraft.
The table describes the differences from the original 1.21.1 project.

| Area | Original NVIDIA edition | This edition |
| --- | --- | --- |
| Game versions | 1.21.1 on three loaders | 9 versions and 19 game/loader combinations. See the [version table](docs/WINDOWS.md) and [catalog](project-state.json). |
| Java | Java 21 | All games run on Java 25. Compilation targets Java 25 for 26.4.1 and Java 21 for the listed 1.20.x and 1.21.x versions. |
| Fabric | Fabric Loader and Fabric API | Fabric Loader without a Fabric API dependency. Models that rely on the Fabric Renderer API still need testing. |
| Windows installation | Official Minecraft Launcher and Prism Launcher | Adds Chinese guided setup, a Java picker, classic and Store profile selection, custom game directories, a preview and profile backups. |
| Game and graphics | English UI and commands, Remix rendering | Adds Chinese settings and command feedback, diagnostics for startup and graphics compatibility, and changes to outlines and enchanted-item rendering. |

For this edition, extract the Windows ZIP built by
[`packaging/build-windows.ps1`](packaging/build-windows.ps1) and run
`install.bat`. The local win64 bundle contains the renderer and its runtime.
It omits the optional world and materials described under [Download](#download).

Windows x64 checks included builds, automated tests and isolated installations
using loader-generated version files and temporary launcher profiles.
Using the official launcher and Java 25, we entered a world with RTX enabled
on 1.21.1 Fabric and on 26.4.1 Fabric and NeoForge. The 26.4.1 Forge build
has passed build and installation checks. Its in-game test is still pending. These results do not establish compatibility with every mod,
ARM64 or every Windows configuration. Back up worlds before changing versions.

## What To Expect

This is a beta. It was built as a technology showcase, but we love Minecraft
and want it to succeed as a rendering mod. We tuned it against one showcase
world, built for this project by [BlockWorks](https://www.blockworks.uk/) (see
[Showcase World And Materials Pack](#showcase-world-and-materials-pack)), and the places
that world visits are where it looks and runs best. We have worked hard to fix
as many issues as we could, but it ships with
[known issues](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues),
and there are certainly bugs yet to be discovered.

Three areas have had less attention than the rest:

- **Other mods.** It has had limited testing alongside other mods, and a
  renderer that takes over the scene the way this one does is likely to
  conflict with anything that changes rendering or the chunk pipeline.
- **A full playthrough.** Blocks, mobs, dimensions, and situations the showcase
  never reaches have had less care, and some will look wrong or run slowly.
- **Minecraft versions.** The default is 1.21.1. Experimental builds include
  1.20.1 on Fabric and Forge, 1.20.3, 1.20.4 and 1.21.4 on Fabric, 1.20.5
  on Fabric and NeoForge, and 1.20.6, 1.21 and 26.4.1 on all three loaders.
  Choose a matching [game and loader](docs/WINDOWS.md). Unlisted versions
  have no build in this edition.

We hope the community helps fill it out. If something breaks,
[report it](docs/PLAYING.md#reporting-a-bug); if you can fix it, see
[Contributing](#contributing).

## Download

Look for a Windows installer ending in `-win64-zh-CN.zip` on the
[Releases page](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases). If no installer is published yet,
follow the [build guide](docs/GETTING_STARTED.md) and run
`packaging/build-windows.ps1 -Arch win64`. GitHub source archives and the
thin JARs under `components/` cannot be installed directly.

## Install in four steps

1. Extract the installer bundle. If you use the official Minecraft Launcher,
   start the matching game version once, then close the game and launcher.
2. Double-click `install.bat`. Choose the game version, official launcher or Prism, the
   renderer, a loader and Java 25. Select the materials and showcase world
   if included. Review the profile and game directory, then press Y to install.
3. Open the launcher and sign in. Start the profile or Prism instance shown
   at the end of the installation.
4. Create a test world and check `/rtx status` in chat. For a compatible
   version with the showcase world installed, you can also open **NVIDIA RTX Demo**.

The step-by-step version, with launcher advice and troubleshooting, is in
[Playing](docs/PLAYING.md).

## Requirements

- Windows 10 or 11, x64 or ARM64.
- A [supported Minecraft Java Edition version](docs/WINDOWS.md) on a Microsoft account that owns the game.
- A GeForce RTX 30-series or newer GPU with NVIDIA driver 616.92 or newer.
- About 5 GB of free disk space while installing; about 3 GB stays in use.
- An internet connection while the installer runs.
- 16 GB of system memory is recommended.

The installer sets up the selected loader and RTX Remix runtime. It can use
an existing Java 25 installation or download one. The Fabric build uses
Fabric Loader alone. The installer leaves existing copies of Fabric API in
place for any other mods that require it.

Building from source requires JDK 21 for Gradle and the native bridge.
Set `JAVA25_HOME` to a full JDK 25 to compile 26.4.1 and run Java 25 tests.
Set `JDK17_HOME` to JDK 17 as well when building Forge for Minecraft 1.20.1.
Development launches use Java 25 and Prism Launcher signed in to a Microsoft
account that owns the game. See the [prerequisites](docs/GETTING_STARTED.md#prerequisites).

## Crash Reports And Privacy

The mod collects no data of its own. The RTX Remix runtime it carries can send
basic session information and crash reports to NVIDIA. Its First Use Guide asks
about both, with both on by default. Versions with the RTX Remix Graphics
Settings menu also provide a Permissions tab to change them.
[Crash Reports And Privacy](docs/PLAYING.md#crash-reports-and-privacy) lists
what is sent.

## What it does

These features describe the default 1.21.1 build. The 26.4.1 beta captures
terrain, water, entity and held-item models, quad particles, sky, clouds
and selected block lights. The Copper Beacon, camera paths and in-game
settings screen have yet to be ported.

**Every block, mob, and item is lit by a path tracer.** Light bounces off walls,
through glass, and out of torches the way it does in a film renderer, so shadows,
reflections, and the colour a nearby block casts on its neighbours are all
computed rather than painted in.

**The look follows the game.** Time of day, weather, and being underwater each
bring their own lighting, and a map author can attach a look to a place in the
world. Nothing needs switching on.

**A new block.** The Copper Beacon is a directional lamp you can place or
carry, and its beam is a real light that picks out walls, rain, and anything
standing in it.

**Camera flythroughs.** Record a path by walking it, then replay it, for a video
or for an exact before-and-after comparison.

**A settings screen in the game.** Distances, framerate, sky, lighting,
exposure, and materials, all in Options, with no config files to edit, and a
button into Remix's own Graphics Settings for the quality tier.

## Showcase World And Materials Pack

Full releases may offer two extras. The local Windows ZIP omits both.
Check compatibility before using an older world or pack with 26.4.1.
The beta uses the active block atlas and does not bundle the 1.21.1
baseline PBR textures.

- **RTX Remix Materials**, a texture resource pack created by an art team at
  NVIDIA, is the look the renderer was made for, and the recommended way to
  play. The installer turns it on above the textures built into the mod and
  below your own packs. On 1.21.1, the mod's baseline textures give vanilla
  simpler materials when the pack is absent. Its normal and specular maps follow the
  [LabPBR standard](https://shaderlabs.org/wiki/LabPBR_Material_Standard), so
  other renderers and shader packs that read LabPBR may be able to use it too,
  but it has only been tested with this mod. Its `_sss` subsurface maps are
  this mod's own addition, described in
  [Resource Packs](docs/RESOURCE_PACKS.md).
- **RTX Remix Showcase World**, the map the renderer was tuned against, was
  built for this project by BlockWorks: [website](https://www.blockworks.uk/),
  [YouTube](https://www.youtube.com/@BlockWorksYT),
  [X](https://x.com/BlockWorksYT), and
  [Instagram](https://www.instagram.com/blockworks/). The installer unpacks it
  as **NVIDIA RTX Demo** under Singleplayer, and never overwrites a copy you
  already have.

To add either by hand, take `RTX-Remix-Materials-<version>.zip` or
`RTX-Remix-Showcase-World-<version>.zip` from the release and follow
[Installing Without The Installer](docs/PLAYING.md#installing-without-the-installer).

## Start Here

| You want to | Read |
|---|---|
| Play with path tracing | [Playing](docs/PLAYING.md) |
| Check the known issues | [Issue tracker](https://github.com/obsidianplusplus/rtx-remix-minecraft/issues) |
| Play on a server | [Multiplayer](docs/PLAYING.md#multiplayer) |
| Configure the renderer | [Settings](docs/SETTINGS.md) |
| Look up a command, a key, or a mod-added block | [In-Game Guide](docs/IN_GAME_GUIDE.md) |
| Give your own map its own lighting | [Gameplay-driven profiles](packaging/rtx-remix/mods/minecraft-logic/README.md) |
| Make a texture pack this renderer understands | [Resource Packs](docs/RESOURCE_PACKS.md) |
| Record a camera flythrough | [Camera Paths](docs/CAMERA_PATHS.md) |
| Install, repair, or uninstall in detail | [packaging/INSTALL.md](packaging/INSTALL.md) |
| Build and run from source | [Getting Started](docs/GETTING_STARTED.md) |
| Understand loader and version ownership | [Multi-Loader Architecture](docs/MULTI_LOADER_ARCHITECTURE.md) |
| Tune the developer knobs behind the renderer | [Tuning](docs/TUNING.md) |
| Diagnose a rendering or native integration problem | [Rendering Diagnostics](docs/RENDERING_DIAGNOSTICS.md) |
| Contribute a change | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Report a bug | [Reporting a Bug](docs/PLAYING.md#reporting-a-bug) |
| Report a security vulnerability | [SECURITY.md](SECURITY.md) |
| See what changed | [Releases](https://github.com/obsidianplusplus/rtx-remix-minecraft/releases) |

## Source And Tooling Layout

| Path | Purpose |
|---|---|
| `renderer-core/` | Loader-neutral renderer behavior, resources, frame ordering, and core tests |
| `versions/<version>/minecraft/` | Capture, game integration, UI, and tests shared by that Minecraft target |
| `versions/<version>/<loader>/` | Thin declared loader adapter for that Minecraft target |
| `rtxremix-java/` | Minecraft-agnostic Java facade and JNI bridge over the RTX Remix C API |
| `tools/` | Developer launcher, benchmarks, profiling, SDK staging, and development installation |
| `packman/` | Packman bootstrap and runtime package pins |
| `packaging/` | Multi-loader release installer, runtime defaults, and distribution payload |
| `docs/` | Player, authoring, and source-build guides |

## Contributing

External contributions are welcome, and the gaps above are where help matters
most: compatibility with other mods, coverage of the blocks, mobs, and places a
real playthrough reaches, and performance on hardware we do not have. Fork this
repository, create a development branch, and submit a pull request. Sign off
each commit with `git commit -s` to certify it under the
[Developer Certificate of Origin](https://developercertificate.org/); there is
no Contributor License Agreement to sign. See [CONTRIBUTING.md](CONTRIBUTING.md)
for the full guidelines.

Renderer behavior lives in `renderer-core/`, and version-specific Minecraft
integration lives under `versions/<version>/minecraft/`. Loader modules
declared by `project-state.json` only register events, translate signatures,
and provide genuine loader differences. The neutral root enumerates that
catalog for build, test, package, and release tasks. The [version table](docs/WINDOWS_ZH.md)
lists the available builds. See
[Multi-Loader Architecture](docs/MULTI_LOADER_ARCHITECTURE.md) for the
approachable overview and [AGENTS.md](AGENTS.md) for detailed invariants and
validation rules.

## License

This project is licensed under the Apache License, Version 2.0 (`Apache-2.0`).
See the [LICENSE](LICENSE) file. Attribution notices are in [NOTICE](NOTICE),
and third-party software distributed with this project is documented in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The mod JAR and the
installer bundle on the Releases page also carry the RTX Remix runtime, whose
NVIDIA components are covered by their own license terms;
THIRD_PARTY_NOTICES.md lists them.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR
MICROSOFT. Minecraft is a trademark of Mojang Synergies AB.

NVIDIA, GeForce, and RTX are trademarks and/or registered trademarks of NVIDIA
Corporation in the U.S. and other countries.
