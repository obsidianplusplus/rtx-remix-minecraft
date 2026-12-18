# 资源包制作

[English](RESOURCE_PACKS.md) · **简体中文**

渲染器从已启用的包读取原版颜色纹理，再查找同目录的 [LabPBR 配套图](https://shaderlabs.org/wiki/LabPBR_Material_Standard)，一次转换成路径追踪所需的材质通道。`_sss` 为本项目扩展。无需逐纹理编写材质文件，图集默认值和配套图共同决定表面材质。另有 JSON 规则定义真实的方块光源。

## 快速开始

1. 在「选项」「资源包」中将自己的包放在模组内置资源之上。Fabric 的内置项为 `fabric`，Forge 和 NeoForge 为 `mod_resources`。用户替换的资源优先，未替换的仍取内置值。
2. 以荧石为例，在颜色图旁添加 `assets/minecraft/textures/block/glowstone_s.png`。需发光的区域把透明通道设在 1 至 254 之间。
3. 按 F3+T 重载资源、重建图集并重读光源规则，无需重启。
4. 查 `logs/latest.log` 里 `BlockTextureManager` 和 `BlockLightRuleManager` 的重载结果。替换已有资源并不一定改变总数，最终看游戏画面。

## 内置基础材质

JAR 自带发光方块的 `_s`、树叶与草等植被的 `_sss`，以及天空和粒子颜色图，无需单独启用。方块图集传给 `LabPBRConverter.blitEmissive` 的发光回退值为零，原版光照等级不会自动产生表面辉光。即使是荧石，缺少对应 `_s` 也会发暗。

基础资源位于 `versions/1.21.1/minecraft/main/resources/assets/`，遵循[仓库许可](../LICENSE)。火把这类只有局部发光的图需要像素对齐，重画颜色图时应同步提供自己的 `_s`。

## 通道速查

`glowstone.png` 对应 `glowstone_n.png`、`glowstone_s.png` 和 `glowstone_sss.png`。三者相互独立，均可省略。

| 文件 | 通道 | 解释 |
| --- | --- | --- |
| `_n` | R、G | 法线 X 和 Y，Z 由它们重建 |
| `_n` | B | 环境遮蔽，乘入基础颜色 |
| `_n` | A | 高度。视差位移在地形为 0.25 格，粒子为 0.02 格 |
| `_s` | R | 感知平滑度，粗糙度为 `(1 - R/255)²` |
| `_s` | G | 反射率。230 及以上算金属，不区分彩色反射或金属种类 |
| `_s` | B | 65 至 255 映射为从零到最大的散射厚度，65 以下的孔隙率区间忽略 |
| `_s` | A | 低于 255 时按基础颜色乘 `A/254` 发光，255 表示不发光 |
| `_sss` | RGB | 光穿过表面时的散射颜色，属于此模组的扩展 |

对应转换见 `LabPBRConverter`。没有配套图时使用平坦法线、高度 255、哑光、非金属、无散射和无发光。配套图可平铺，16×16 能覆盖 32×32 颜色图。整块金属可以只制作一张纯色小图。

配套图按文件读取，不能直接作为模型纹理。若被拼入图集，远处读取较粗 mip 层时会污染邻近纹理。`LabPBRSidecarFilter` 排除配套图的条件是同图集有对应基本名称，并且图集的目录来源能把带后缀的精灵映射到真实文件 `textures/<source>/<去掉前缀的名称>.png`。包括粒子这种空前缀的图集也检查。无 `pipe.png` 的 `pipe_n.png` 仍是独立纹理。用 `single` 将石头起别名 `panel_n`，若没有同名文件，也不会被过滤。

## 动画纹理

`AtlasAnimationForwarder` 逐帧更新配套图，保证环境遮蔽和其他通道与颜色同步。有两种形式。

- **完整帧条**　逐帧匹配颜色图的尺寸和数量。`lava_still_s.png` 和底图同为 16×320，包含 20 帧 16×16。`lava_flow.png` 为 32×512，若配套条宽 16 会读错偏移。帧时间来自颜色图的 `.mcmeta`，配套图不用另写，插值会一并执行。
- **单帧图**　材质不随动画变化时，一帧平铺至每一帧。这种形式才允许自由调整分辨率。

## 次表面散射

`BlockTextureManager` 按绘制方式选择路径。实心方块使用扩散配置，颜色优先取 `_sss`，没有时取基础颜色。大部分植被属于镂空方块，使用 `_s` 蓝色通道控制厚度，`_sss` 控制单次散射颜色。叶片、草、藤蔓和发光地衣适合单独制作，厚实方块通常无需专门制作。

## 方块发光的两种方式

**表面自发光** 来自 `_s` 的透明通道。地形基础强度为 100，可在材质页调整。灯笼和海泡菜通过表面发光，避免大量微小光源分散采样。`BuiltinEmission` 将灯笼的美术发光值提升到 2.5 倍。含水海泡菜没有指定发光图时，芽尖自动发光。自定义 `_s` 发光会替代它。

**独立方块光源** 由规则提供位置、形状、颜色和强度，可用照明页的方块光源表分类调整。两种方式可并用。都没有时，方块只接受邻近照明。已放置的铜信标由方块实体管理动态光源，手持版本由 `LightManager` 管理，不要再为它添加一套规则光源。

## 方块光源规则

每条规则对应一个 JSON 文件，路径和最小示例如下。

```text
assets/<namespace>/rtx_remix/block_lights/<name>.json
```

```json
{
  "blocks": ["minecraft:shroomlight"],
  "light": {
    "type": "sphere",
    "position": { "type": "centroid" },
    "radius": 0.4,
    "color": [1.0, 0.5, 0.2]
  }
}
```

### 规则字段

| 字段 | 含义 |
| --- | --- |
| `blocks` | 必填非空数组，可列出方块 ID 或 `#namespace:tag` |
| `when.properties` | 可选的方块状态属性映射，每项都要满足 |
| `light` | 单个光源对象 |
| `lights` | 光源对象数组。可与 `light` 同时使用，合计至少提供一个光源 |

### 光源字段

| 字段 | 默认 | 说明 |
| --- | --- | --- |
| `type` | `sphere` | 球 `sphere`、圆柱 `cylinder`、矩形 `rect` 或圆盘 `disk` |
| `position` | 模型质心 | 局部偏移 `{"type":"offset","x":0.5,"y":0.5,"z":0.5}`、朝向偏移 `{"type":"facing_offset","base":[0,0,0],"property":"facing","scale":1.0}` 或 `{"type":"centroid"}` |
| `color` | 推导颜色 | `[r,g,b]` 各分量非负，可超过 1 |
| `intensity` | 原版亮度乘 5 | 辐亮度，必须大于 0 |
| `radius` | `0.2` | 球或圆柱半径，必须为正 |
| `axis` | `[0,1,0]` | 圆柱轴向，也支持 `facing`、`facing_opposite`、`facing_axis` |
| `axisLength` | `1.0` | 圆柱长度，必须为正 |
| `xAxis`、`yAxis` | `[1,0,0]`、`[0,1,0]` | 矩形或圆盘所在平面的两根轴 |
| `xSize`、`ySize` | `1.0` | 矩形半宽和半高，必须为正 |
| `xRadius`、`yRadius` | `0.5` | 圆盘两个半径，必须为正 |
| `direction` | `[0,0,-1]` | 矩形或圆盘朝向，也可用上述三个朝向关键字 |
| `volumetricRadianceScale` | `0.5` | 对体积雾的辐亮度贡献倍率，必须非负 |

`BlockLightRuleManager` 遇到错误时跳过该文件并在 `logs/latest.log` 标明来源和原因，例如 `missing array blocks`、`rule must define light or lights` 或 `unknown light type`。其他文件继续加载。

### 覆盖内置规则

`BlockLightDefaults` 在 Java 中生成内置规则，命名空间是 `rtxremix`。同一路径的文件会完整替换内置规则，优先级更高的资源包获胜。没有可直接复制的内置 JSON。

替换时原规则的强度基准也会消失。火把和营火原来乘 7.5，其他内置光源乘 5。建议在自定义规则中显式指定强度。玩家设置的倍率仍生效。规则必须包含光源，因此不能通过提供空规则删除内置光源，玩家可在设置中关闭。

### 三个例子

在 `assets/rtxremix/rtx_remix/block_lights/torch.json` 调整火把颜色，保留形状和亮度。

```json
{
  "blocks": ["minecraft:torch"],
  "light": {
    "type": "sphere",
    "position": { "type": "offset", "x": 0.5, "y": 0.7, "z": 0.5 },
    "radius": 0.08,
    "intensity": 1575.0,
    "color": [0.2, 0.6, 1.0]
  }
}
```

该强度来自光照等级 14 乘 5，再乘 3 补偿半径缩至 0.08 损失的表面积，最后乘内置倍率 7.5。

在 `assets/mypack/rtx_remix/block_lights/redstone_lamp.json` 仅为点亮的红石灯添加光源。

```json
{
  "blocks": ["minecraft:redstone_lamp"],
  "when": { "properties": { "lit": "true" } },
  "light": {
    "type": "sphere",
    "position": { "type": "centroid" },
    "radius": 0.4,
    "color": [1.0, 0.7, 0.4]
  }
}
```

按标签批量匹配方块。

```json
{
  "blocks": ["#minecraft:candles"],
  "when": { "properties": { "lit": "true" } },
  "light": {
    "type": "sphere",
    "position": { "type": "offset", "x": 0.5, "y": 0.6, "z": 0.5 },
    "radius": 0.05
  }
}
```

## 颜色和强度的来源

`BlockTextureManager.getLightColorForBlock` 按以下优先级取第一个可用值。

1. 规则里的 `color`。
2. `KNOWN_LIGHT_COLORS` 中为该原版方块指定的颜色。
3. ID 含 `candle` 时的暖色。
4. 按亮度加权的像素平均色，暗像素权重很小，火把因此偏向火焰颜色。
5. 暖白色回退值。

已指定颜色的方块更换基础图不会改变光色，应显式写 `color`。强度先取 `intensity` 或原版亮度乘 5，再乘规则基准和玩家设置倍率。

## 粒子

`assets/<namespace>/textures/particle/<name>_s.png` 与 `_n.png` 放在粒子颜色图旁。`ParticleAtlasManager` 不读 `_sss`。粒子发光基础强度 40，透明度测试阈值 10，视差位移 0.02。方块破坏粒子等使用地形图集的粒子直接继承方块材质。

火把主要靠火焰粒子产生点亮效果。`flame_s.png` 和 `soul_fire_flame_s.png` 比火把纹理上的少数亮像素更重要，并影响手持火把的 `HeldItemFlame`。

## 实体和运行时图集

`RemixEntitySubmitter` 为 `textures/entity/` 中的纹理读取全部三类配套图，发光强度 100。旗帜、盾牌图案和床会随配套图重新拼接。末地传送门与折跃门使用 `textures/entity/end_portal.png` 和 `textures/environment/end_sky.png` 分层烘焙，二者均影响两个表面。它们不读配套图、不反射光，发光强度 4。掉落和手持的方块物品沿用方块图集。下载的玩家皮肤没有独立配套图路径。

## 天空和天气

`textures/environment/sun.png` 与 `moon_phases.png` 形成程序化天空上的自发光四边形，基础辐亮度分别为 8.0 和 0.2。重绘可改变形状和颜色。经典云形状由 `textures/environment/clouds.png` 决定，天气渲染读取 `textures/environment/rain.png`。

## 排查

不发光先看 `_s` 是否缺失或透明通道全为 255。光色发白时显式设置 `color`。规则无效时在日志搜 `Skipping block light rule`，检查路径、方块 ID 和包顺序。动画错位时检查每帧尺寸、帧数或改用单帧图。整体亮度异常时检查覆盖规则是否丢失内置倍率。改动后按 F3+T 并观察实际效果。

另见[设置](SETTINGS.zh-CN.md)、[场景配置](../packaging/rtx-remix/mods/minecraft-logic/README.md)与[游戏内指南](IN_GAME_GUIDE.zh-CN.md)。
