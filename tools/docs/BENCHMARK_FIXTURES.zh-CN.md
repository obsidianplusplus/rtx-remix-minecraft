# 基准测试的世界和相机素材

[English](BENCHMARK_FIXTURES.md) · **简体中文**

一份测试场景包括存档、相机路线、资源包和配置，放在被 Git 忽略的 `tools/assets/worlds/`。导入自己的存档不需要远程服务。下载已经发布的版本则需要已配置的来源和具体版本号。实际运行方式见[基准测试](BENCHMARKING.zh-CN.md)。

## 目录

```text
tools/assets/worlds/<world>_<version>/   例如 MyWorld_v0.1.0
  world/          要复制到游戏目录 saves/rtx-benchmark 的存档
  cameras/        版本 1 的 JSON 相机路径
  resourcepacks/  世界专用资源包，文件夹或 ZIP
  config.json     世界专用设置，可省略
```

下文 `<gameDir>` 指本次检出的 Prism 实例，便携版为 `run-prism/instances/rtx-remix-dev/.minecraft`。目录包含版本号，因此同一世界可并存多个版本。直接把原始存档文件放入版本目录时，CLI 在下次启动、列举或导入时整理进 `world/`。无版本名目录可临时运行但不能锁定。

不要把资源包放在 `world/` 内。`world update` 会用 `<gameDir>/saves/rtx-benchmark` 整体替换此目录。

## 版本锁定和相机优先级

默认配置锁定演示世界。自己的场景在 `tools/config.local.json` 中指定名称、具体版本和相机。

```json
{
    "world": {
        "name": "MyWorld",
        "version": "v0.1.0",
        "camera": "benchmark"
    }
}
```

示例名称不代表可下载的包，应先导入或暂存。`runner.ensure_world_staged` 信任已有且没有包标记的本地存档。目录缺失或标记不匹配时，需配置 `world.remote` 才能获取。远程源来自 `packman/config.packman.xml`。

版本名使用 `v主版本.次版本.修订号`。修改世界内容增加次版本，仅调整路线和配置增加修订号。每个发布版本都是独立完整快照，不修改已分发版本。

`run` 和 `world launch` 在缺失或不匹配时才取得锁定版本。指定其他本地版本用 `--version v0.1.0`，`--ci` 固定使用锁定项并拒绝其他世界。未锁定的世界名会尝试本地无版本或已有版本目录。没有存档时先导入，或提供远程可获取的具体版本。

Packman 应在目标目录生成 `.<package>@<version>` 标记。报告成功但标记缺失时，工具等待几秒再试一次。仍缺失通常是最后重命名失败。检查提示中的目录是否被索引、同步或安全软件占用，释放后重试。

相机名按以下优先级选择。

1. 显式 `--camera`。
2. 世界自身 `config.json` 的 `camera`、`defaultCamera` 或 `cameraPath`。
3. 所选锁定世界的 `world.camera`。
4. 内置名称 `simple`。

选名不生成路线，必须存在对应的版本 1 JSON。世界的默认相机对本地和锁定运行都有效，配置中的 `world.camera` 只负责锁定世界没有声明时的回退。临时改变传 `--camera`，更换回退值修改本地设置，修改世界默认值则应发布新场景版本。`doctor` 和 `run --dry-run` 会显示实际选择。要复现实验还应记录显式参数。

## 逐世界配置

`tools/assets/worlds/<world>_<version>/config.json` 在共享、基准和本地配置之后深度合并，忽略其 `world` 键，避免场景把测试指向另一世界。显式 CLI 资源包和预设最后生效。更换世界名称时清除旧的 `version`、`camera`、`package`，更换材质包名称时清除旧版本和包名。`remote`、`mode`、`stageName` 等其他键继续合并。

```json
{
    "defaultCamera": "flythrough",
    "resourcePacks": ["world-demo-pbr"],
    "screenshots": { "count": 5, "frames": [120, 360] },
    "worldSanitizer": { "stripEntitiesOnStage": true }
}
```

玩家身份仍取自 Prism 中选定的 Microsoft 账号。`resourcePacks` 以顺序列出场景自己的包名，省略 `file/`，ZIP 还可省略扩展名。运行器从 `resourcepacks/` 复制，顺序由低到高是原版、加载器内置资源（Fabric 为 `fabric`，Forge 与 NeoForge 为 `mod_resources`）、世界资源包、可选美术包。省略该字段就不启用世界资源包。解压目录便于逐文件对照。

旧场景可能列出退役的 `rtx-remix` 基础包。找不到同名本地目录或 ZIP 时会丢弃该项，提示写入标准错误，避免污染 `doctor --json`。只清理能准确识别的旧生成包。同名世界资源包的暂存副本会有 `.rtx-remix-world-pack` 标记，源文件不变。

`worldSanitizer.stripEntitiesOnStage` 只删除暂存副本的 `entities` 目录，移除存下来的生物、掉落物、展示框、船、矿车，保留地形与方块实体。用于规避损坏的实体区域文件，不能用这种场景证明实体渲染正确。单次操作可给 `run` 或 `world launch` 传 `--strip-entities`。

## 制作和更新

以下操作先创建示例场景，再启动一个工作副本。相对路径从仓库根解析，`world update --source` 同理。

```batch
tools\rtx.bat world import <save-directory> --name MyWorld_v0.1.0
tools\rtx.bat world launch MyWorld --version v0.1.0 --resource-pack none
```

在游戏内修改世界并准备相机。

```text
/rtx camera record benchmark
```

按 R 开始，沿路线飞行，再按 R 保存。托管会话会同时写入场景 `cameras/` 和 `<gameDir>/camera-paths/<场景目录名>/`。需稳定游戏条件时可执行以下规则。

```text
/gamerule doDaylightCycle false
/gamerule doWeatherCycle false
/gamerule doMobSpawning false
/time set 6000
```

关闭客户端，确认工作副本对应正确目标，再将修改复制回去。**执行基准前要确认本机没有其他 Java 工作负载**，原因见[客户端管理](LAUNCHER.zh-CN.md#开发客户端)。

```batch
tools\rtx.bat world update MyWorld_v0.1.0
tools\rtx.bat run --world MyWorld --version v0.1.0 --camera benchmark --resource-pack none --runs 1
```

`world import` 新建目录，`world update` 要求完整的已有目录名，包括版本后缀。更新只替换 `world/`，不会从上次启动推断版本，旁边的路线和配置保留。自动化场景应直接写入严格版本 1 JSON，因为游戏内命令只准备录制。

重用已有路径时把 JSON 放到目标场景的 `cameras/`，`--camera` 传不含扩展名的文件名。导入只复制存档，完整场景的相机和资源包需另行复制。`camera list MyWorld --version v0.1.0` 只列出文件，`run --dry-run` 才验证所选路线。

### 玩家记录

`level.dat` 中 `Data.Player` 的 `abilities.flySpeed` 和 `walkSpeed` 会原样复制。快速飞行后保存会影响他人交互速度和区块流送。基准每帧写入姿态，行为不同。分发前用保留类型的 NBT 查看器检查 `level.dat` 和 `level.dat_old`。1.21.1 普通值为浮点数 `0.05` 和 `0.1`。如有意修改，请记录到场景说明。

### 区域覆盖

成功漫游不证明覆盖区域或世界配置。检查以 `rtx zone define` 开头的命令方块、`world/data/rtx_remix_zones.dat` 和 `world/rtx-remix/confs/`，分别参考 `MarkerBlockScanner`、`ZonePersistentState`、`ZoneRegistry`、`ConfLayerDriver`。若测试地图覆盖，用 `/rtx zone define` 或标记方块建立区域，带上对应世界配置，让相机路线穿过渐变边界。详见[区域制作](../../packaging/rtx-remix/mods/minecraft-logic/README.md#quick-start-a-zone-and-shipping-it-in-your-map)。

### 在游戏外编辑世界

先备份，再编辑 `world/region/`。托管客户端打开的是复制后的存档，因此编辑源场景后要重新启动以暂存并检查。不要在刷新工作副本前执行 `world update`，否则会用旧副本覆盖修改。若编辑的是工作副本，先确认没有客户端持有 `session.lock`。

Anvil 区域头部为 8 KiB。前 4 KiB 记录每区块三字节扇区偏移和一字节扇区数，后 4 KiB 为时间戳表。区块记录先是四字节长度，再是一字节压缩方式。应识别真实压缩方案与外部数据标记，不能假设一律为 zlib。

自制编辑器需保留 NBT 标量和列表元素类型，先验证真实解码区块可逐字节往返。只重新序列化变化的区块，其他压缩数据原样复制并核对。方块修改后清除过期 `Heightmaps`，设 `isLightOn` 为 0 让游戏重算。1.21.1 的 `block_states` 调色板仅保留用到的项，各项占 `max(4, bitLength(paletteSize - 1))` 位，不能跨 long。单项调色板省略 `data`，数组长度错误会导致区块不可读。

删除整个区块会重新生成全高 16×16 列，可能毁掉人工地形或留下接缝。精细场景优先按方块编辑。MCA Selector 与 Amulet 分别可用于区块和方块级可视化编辑，先确认支持该版本。

## 下载和版本清点

本地制作无需远程服务。下载发布素材时，在 `tools/config.local.json` 设置名称、版本及 `world.remote`、`resourcePack.remote`。可用 `package` 覆盖推导包名。以下名称需要换成实际可访问的包。

```json
{
    "world": {
        "name": "ExampleWorld",
        "version": "v1.0.0",
        "package": "example_world",
        "remote": "example-remote"
    },
    "resourcePack": {
        "mode": "pinned",
        "name": "ExampleArt",
        "version": "1.0.0",
        "package": "example_art",
        "remote": "example-remote"
    }
}
```

```batch
tools\rtx.bat world versions
tools\rtx.bat world fetch
tools\rtx.bat resourcepack versions
tools\rtx.bat resourcepack fetch
```

`versions` 只列已锁定或已暂存的版本，不查询远程目录。JSON 包含 `name`、`pinned`、`versions`，每个版本含 `version`、`staged`、`pinned`。`fetch` 默认使用锁定值，也可传 `--version`，未锁定时必须显式指定。下载不会改变锁定值。一次试用美术包可用 `--resource-pack <name>@<version>`。发布时配置和对应文件必须同时可用。

## 运行时的相机存储

运行时目录为 `<gameDir>/camera-paths/<world-key>/<name>.json`。普通会话用存档目录名，托管会话使用触发文件的 `cameraStorageKey`，即带版本号的场景目录名。若指定场景自身的 `cameras/`，录制会写两份并报告两处位置，否则只写运行时副本。

读取顺序为比场景源更新的运行时副本、场景源文件、运行时副本、运行时目录内的 `fixture/` 只读暂存。父目录中同名个人文件优先。测试新暂存路线前可先改名保存个人副本。重新录制后应发新版本，更新锁定与所有缓存使用者。

## 迁移相机格式

版本 1 拒绝带 `frames` 的旧路径。`run`、`run --dry-run`、`doctor` 会在获取 SDK、构建或启动前验证所选文件，发布前逐条检查。

1. 执行 `tools\rtx.bat world launch <world> --version <version> --resource-pack none`。
2. 用 `/rtx camera record <name>` 和 R 重录各路线。
3. 检查根字段 `version: 1`、路径点 `timeMs`，再用 `/rtx camera play <name>` 复查。
4. 为各路径运行基准，发布新修订号，更新锁定与消费者。

同一世界及其全部相机应作为一个版本发布，避免混合旧格式和新格式。文件细节见[相机路径](../../docs/CAMERA_PATHS.zh-CN.md)。
