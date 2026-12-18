# Windows installation

**English** · [简体中文](WINDOWS_ZH.md) · [Project overview](../README.md)

This independent edition targets Minecraft Java Edition on Windows. Choose
one loader per installation and use **Java 25** with the official launcher,
Prism or a manual installation.

## Game versions and loaders

The full Windows bundle covers **9 game versions and 19 game/loader combinations**.
Minecraft 1.21.1 is the default. Only the listed combinations have components.

| Minecraft | Fabric Loader | Forge | NeoForge | Game runtime |
| --- | --- | --- | --- | --- |
| 26.4.1 (beta) | 0.20.1 | 68.0.0 | 26.4.1.0-beta | Java 25 |
| 1.21.4 (experimental) | 0.20.1 | Unavailable | Unavailable | Java 25 |
| 1.21.1 | 0.20.1 | 52.1.20 | 21.1.265 | Java 25 |
| 1.21 (experimental) | 0.20.1 | 51.0.33 | 21.0.167 | Java 25 |
| 1.20.6 (experimental) | 0.20.1 | 50.2.15 | 20.6.144 | Java 25 |
| 1.20.5 (experimental) | 0.20.1 | No release | 20.5.21-beta | Java 25 |
| 1.20.4 (experimental) | 0.20.1 | Unavailable | Unavailable | Java 25 |
| 1.20.3 (experimental) | 0.20.1 | Unavailable | Unavailable | Java 25 |
| 1.20.1 (experimental) | 0.20.1 | 47.4.29 | Unavailable | Java 25 |

All three 26.4.1 builds are in beta. Fabric and NeoForge reached a single-player
world with RTX enabled through the official launcher. Forge passed build and
installation checks and still needs in-game testing. The earlier gameplay
checks below cover 1.21.1 Fabric. Back up saves
and use a separate game directory for each beta installation.

The Fabric build requires Fabric Loader alone. Existing Fabric API files are
preserved for other mods. The Windows ZIP contains the renderer and the
matching native runtime. Minecraft itself, the optional world and the art
pack are separate.

## Minecraft 26.4.1 beta

**Graphics backend.** On Windows, leave Minecraft's graphics backend on
Default to use OpenGL. An explicit Vulkan selection is respected and
Minecraft renders the vanilla picture. To restore RTX, select Default or
OpenGL and restart the game. If your launcher supports custom game arguments,
you can use `--graphicsBackend OPENGL`. Keep this out of the JVM arguments.

**In-game checks.** Type `/rtx status` in chat for a Chinese diagnostic.
After initialization it shows counts for chunks, terrain pages, entity draws
and path-traced frames with terrain. Minecraft shows the vanilla picture while the first terrain pages
load. Use `/rtx off` and `/rtx on` to switch rendering. If initialization
fails, resolve the reported error and restart the game.

**Scope.** The new client uses RenderPearl and SDL3. The adapter reads
Minecraft's terrain meshes, water, entity and held-item models, and quad
particles. It also handles sky, clouds and selected block lights. Special
models and particles may be missing. Use `/rtx settings` for native graphics settings and Alt+X for the developer menu.
The 1.21.1 settings screen, F8 toggle, Copper Beacon, camera recording and zone editing
commands have yet to be ported. Start with a new test world. Compatibility
with older showcase worlds and resource packs needs separate testing.

## Official Minecraft Launcher

1. Sign in with the Microsoft account that owns the game, run the target
   Minecraft version once, and close both Minecraft and the launcher.
   Back up your saves before switching versions.
2. Extract the whole ZIP into a writable folder and run `install.bat`.
   Choose the matching game version, 安装 (Install), the official launcher
   and a loader. Use separate game directories to keep mod sets apart.
3. If prompted, select the classic or Microsoft Store profile file and
   choose an installation by name and path.
4. Select Java 25, enter a Java directory or `bin\javaw.exe`, or let the
   installer download a matching runtime. Review the preview and confirm.
5. Reopen the launcher, select the profile shown at the end of setup, and
   enter a world. Check `/rtx status`. For 26.4.1, setup preserves existing
   JVM arguments and lets the official launcher choose its defaults when
   the field is empty.

Settings and command feedback are primarily in Simplified Chinese. Minecraft
has its own language selector. Native menus and logs can remain in English.
If rendering fails, save `logs\latest.log` and
`rtx-remix\logs\remix-dxvk.log` from the selected game directory. On hybrid
systems, check the GPU used by the selected `javaw.exe`. Missing required
OpenGL extensions can cause a fallback to vanilla rendering.

This build omits the 3D enchantment glint to avoid black and magenta quads.
Selected-block outlines use decals and can miss edges against the sky.

Use `install.bat` again to upgrade, repair or remove the mod. The thin
components inside the ZIP cannot run without the matching native payload.
See [Playing](PLAYING.md) for detailed instructions.

## Prism and manual installations

- **Prism.** In `install.bat`, select Minecraft, Prism, a loader and Java 25.
  Check the Java path in the instance shown by the wizard. Sign in with the
  account that owns the game and start that instance.
- **Existing modded instance.** Select Java 25 for your architecture and
  install the loader listed above. Put the matching standalone release JAR
  with its native payload in that instance's `mods` directory. If you have
  only the Windows ZIP, use its wizard. See the
  [manual installation instructions](PLAYING.md#installing-without-the-installer).

## Building from source

Set `JAVA_HOME` to JDK 21 for Gradle 8.11.1 and the native bridge. Point
`JAVA25_HOME` at a full JDK 25 for 26.4.1 compilation and Java 25 tests.
The listed 1.20.x and 1.21.x components still target Java 21 bytecode.
For the full archive, set `JDK17_HOME` to JDK 17 as well so ForgeGradle
can compile its mapping injections for Forge 47.4.29 on 1.20.1. Install
Visual Studio C++ Build Tools or, for local x64 builds, point
`LLVM_MINGW_HOME` at a UCRT toolchain containing `bin\clang++.exe`.
Close the game from this checkout before running the following command.

```powershell
.\packaging\build-windows.ps1 -Arch win64
```

The script builds and tests the catalog targets, stores the native runtime
once, and places the archive in `build\distributions`.

## Windows gameplay checks and limits

The official launcher test used a GeForce RTX 5060 Ti with driver 621.47,
Java 25 and Fabric Loader 0.20.1 for 1.21.1. RTX Remix was the only mod in
the isolated game directory. The renderer and SDK reported ready. We took
F2 screenshots after running `/rtx off` and `/rtx on`. The session also
survived a resize from 1120×680 to 3840×2054 and one resource reload.
This session used an earlier local build. Subsequent changes have automated
test coverage only.

After extended play the tested build reached 10,464 retained terrain pages.
The runtime reported `GPU-resident scene exceeded its fixed surface capacity`
and rejected some terrain and entity submissions. The current code delays
terrain uploads after the first rejection. Repeated rejections trigger
retirement of distant meshes, starting with the outermost ring. This
affects only terrain held by Remix and leaves the player's settings and save
intact. If distant terrain disappears, lower render distance and check
`logs/latest.log` and `rtx-remix/logs/remix-dxvk.log` in the game directory.
A long gameplay session under the same load is still needed to confirm recovery.

- **Window resize crash** has additional image handoff synchronization and cleanup. The original native crash has yet to be reproduced here.
- **Memory growth on reload** needs repeated measurements of the Java process's dedicated GPU memory with the same resource pack. One reload cannot rule out a leak.
- **Hybrid graphics** and **windowed presentation** still need matching hardware tests. The language of the native runtime menus depends on NVIDIA's binaries.
- **Large resource packs** can exceed the texture budget. The block atlas and its seven extra maps need up to 23 bytes per pixel before mipmaps. When the estimate exceeds half the maximum Java heap or 1 GiB, the mod uploads only the base color map and preserves animations. Normal, height, roughness, metallic, emissive and subsurface maps are omitted until a smaller pack fits the budget. The base atlas alone can still exceed available GPU memory.
