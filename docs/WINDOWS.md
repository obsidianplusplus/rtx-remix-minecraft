# Windows installation

**English** · [简体中文](WINDOWS_ZH.md) · [Project overview](../README.md)

This independent edition targets Minecraft Java Edition on Windows. Use the
[game and loader table](WINDOWS_ZH.md) to choose a supported combination.
“实验性” marks experimental versions. “未提供” means this build has no
component for that combination. “无对应发行版” means there is no corresponding
loader release. Choose just one loader for each installation.

The official launcher test on Windows x64 reached a world with RTX enabled
on 1.21.1 with Fabric and Java 25. Other combinations, including 1.20.1 with
Fabric or Forge and 1.21.4 with Fabric, still need in-game verification.

The Fabric build requires Fabric Loader alone. Existing Fabric API files are
preserved for other mods. The Windows ZIP contains the renderer and the
matching native runtime. Minecraft itself, the optional world and the art
pack are separate.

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
   enter a world. Check `/rtx status`. Alt+X opens the native developer menu.
   Use `/rtx off` to turn path tracing off.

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

## Building from source

Set `JAVA_HOME` to JDK 21 and `JAVA25_HOME` to the game JDK 25. Gradle 8.11.1
runs on JDK 21. The latter variable also selects Java 25 for tests.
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
