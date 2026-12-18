# 游戏内指南

[English](IN_GAME_GUIDE.md) · **简体中文**

[安装后](PLAYING.zh-CN.md)在聊天栏输入以下客户端命令。单人或服务器均可使用，无需作弊权限。`/rtx`、`/rtx on`、`/rtx off` 和 `/rtx status` 在渲染器未运行时也能使用。其余命令若报未初始化，请先查状态。尖括号表示要替换的参数。

## 开关与状态

| 命令 | 用途 |
| --- | --- |
| `/rtx` | 切换路径追踪 |
| `/rtx on` | 开启路径追踪 |
| `/rtx off` | 切回原版渲染 |
| `/rtx status` | 查看初始化、SDK、总开关及出错原因 |
| `/rtx world` | 切换地形捕获 |
| `/rtx entities` | 切换生物、玩家和掉落物捕获 |
| `/rtx blockentities` | 切换箱子、告示牌、旗帜和床等方块实体捕获 |
| `/rtx particles` | 切换粒子 |
| `/rtx sky` | 切换天空 |
| `/rtx heldlights` | 熄灭或重新点亮自己手里的光源，默认按键 G |
| `/rtx heldlights underwater` | 切换持有者眼睛没入水中时是否保持明火。默认熄灭，与光照设置中的水下火把共用开关 |

分项开关有助于定位问题。报告画面异常时，注明关闭哪一部分可以恢复。

## 画面

多数选项也可以在[设置界面](SETTINGS.zh-CN.md)操作。命令更便于查看数值和重复比较。

| 命令 | 用途 |
| --- | --- |
| `/rtx preset` | 列出 Remix 质量档 |
| `/rtx preset <name>` | 只改变本次会话的质量档，保留原生菜单保存的选择 |
| `/rtx viewdistance` | 显示远处地形的渐隐区间 |
| `/rtx viewdistance auto` | 切换是否跟随游戏渲染距离 |
| `/rtx viewdistance auto on` | 开启自动匹配 |
| `/rtx viewdistance auto off` | 关闭自动匹配 |
| `/rtx culldistance` | 查看光源与实体剔除距离及光照范围 |
| `/rtx culldistance light <chunks>` | 超过指定区块数后不再绘制光源，0 跟随渲染距离 |
| `/rtx culldistance entity <chunks>` | 实体的对应距离，0 跟随渲染距离 |
| `/rtx culldistance reach <blocks>` | 以方块数指定火把的影响范围，更亮的光源更远 |
| `/rtx sky ambient` | 切换天空柔和面光源 |
| `/rtx sky ambient day <strength>` | 调整白天空光强度 |
| `/rtx sky ambient night <strength>` | 调整夜间空光强度 |
| `/rtx sky sun <brightness>` | 调整太阳亮度 |
| `/rtx sky moon <brightness>` | 调整月亮亮度 |
| `/rtx sky minimumopacity <opacity>` | 设置雨和雷暴时日月星辰的最低不透明度，使用归一化数值 |
| `/rtx skyDomeMult <value>` | 调整天穹亮度倍率 |
| `/rtx water` | 显示水面设置 |
| `/rtx water ior <ior>` | 水面折射率，真实水约为 1.33 |
| `/rtx water distance <metres>` | 水变得不透明前的可视距离，单位为米 |
| `/rtx water color <r> <g> <b>` | 水体透射光颜色 |
| `/rtx sss` | 查看树叶、草等镂空方块的次表面散射设置 |
| `/rtx sss cutout transmissionDistance <value>` | 光进入方块内部的深度 |
| `/rtx sss cutout anisotropy <anisotropy>` | 散射光前向传播或回散的程度 |
| `/rtx sss cutout albedo <r> <g> <b>` | 散射光颜色 |
| `/rtx sss cutout albedoTexture on` | 使用方块纹理的颜色 |
| `/rtx sss cutout albedoTexture off` | 使用指定的固定颜色 |
| `/rtx sss cutout reset` | 还原次表面散射默认值 |

修改水和次表面散射会重建已加载地形，画面可能闪烁一次。本节画面命令中仅 `/rtx sky minimumopacity` 会写入设置文件。需要长期保留其他调整时请使用设置页。

## 光照配置与区域

光照配置随时间、天气、水下状态和生物群系渐变。地图作者还可以为特定位置设置区域，详见[场景配置](../packaging/rtx-remix/mods/minecraft-logic/README.md)。

| 命令 | 用途 |
| --- | --- |
| `/rtx conf status` | 查看生效的配置及强度 |
| `/rtx conf status all` | 包括闲置配置和来源 |
| `/rtx conf reload` | 从磁盘重读全部配置，无需重启 |
| `/rtx zone define <name and options>` | 创建或替换区域，默认以当前位置为中心 |
| `/rtx zone list` | 列出区域和所用配置 |
| `/rtx zone remove <name>` | 移除指定区域 |
| `/rtx zone rescan` | 重新扫描已加载区块内标记区域的命令方块 |
| `/rtx zone status` | 显示当前位置各区域的影响强度 |

单人区域随存档保存，多人仅在本机当前会话生效。

## 相机路径

走一遍路线即可录制，用来制作视频或逐帧对比不同构建。存档之间不共享路径，文件格式和时钟说明见[相机路径](CAMERA_PATHS.zh-CN.md)。

| 命令 | 用途 |
| --- | --- |
| `/rtx camera` | 查看当前路径、进度及录制或播放状态 |
| `/rtx camera status` | 同上 |
| `/rtx camera record <name>` | 准备录制，按 R 开始，再按 R 保存 |
| `/rtx camera play <name>` | 从头按实时速度播放 |
| `/rtx camera play <name> time` | 显式选择实时时钟 |
| `/rtx camera play <name> fixed-60` | 每渲染一帧推进 1/60 秒，帧率低时变慢 |
| `/rtx camera seek <seconds>` | 跳到已加载路径的指定秒数 |
| `/rtx camera seek <name> <seconds>` | 加载路径并停在指定秒数 |
| `/rtx camera pause` | 暂停 |
| `/rtx camera resume` | 继续 |
| `/rtx camera stop` | 停止播放或取消尚未保存的录制 |
| `/rtx camera time day` | 改为早晨 |
| `/rtx camera time noon` | 改为正午 |
| `/rtx camera time sunset` | 改为日落 |
| `/rtx camera time night` | 改为夜间 |
| `/rtx camera time midnight` | 改为午夜 |
| `/rtx camera time <ticks>` | 设定精确时刻，范围 0 至 23999 |

## 静态镜头

静态镜头保存位置、朝向、时间、天气、路径追踪和云的状态。构图后在聊天栏标记，立即写入当前世界的 `docs` 镜头集，工具可在相同位置重新拍摄。

| 命令 | 用途 |
| --- | --- |
| `/rtx shot` | 列出镜头 |
| `/rtx shot list` | 同上 |
| `/rtx shot mark <name>` | 以指定名称记录当前姿态和场景，覆盖同名镜头 |
| `/rtx shot remove <name>` | 移除指定镜头 |

## 诊断

| 命令 | 用途 |
| --- | --- |
| `/rtx lights` | 按类型统计已加载地形中的方块光源及本帧实际绘制数量 |
| `/rtx benchmark` | 按固定相机路线运行并写出帧时间报告 |
| `/rtx benchmark status` | 查看测试进度 |
| `/rtx benchmark stop` | 中止正在运行的基准测试 |

先用 `/rtx camera record simple` 录制当前世界的 `simple` 路线。报告位于游戏目录的 `benchmark\results\`。基准测试进行时不能使用相机命令。

## 按键

| 默认按键 | 功能 |
| --- | --- |
| F8 | 切换 RTX 渲染，物品栏上方显示状态 |
| Alt+X | 打开原生开发者菜单或关闭当前 Remix 菜单。菜单接管键鼠和 Esc，可以用自己的关闭按钮退出 |
| G | 切换手持光源，包括火焰、辉光和铜信标光束。只改变本机自己手中的物品 |
| R | 准备录制后开始或保存 |
| = 和 - | 录制中前进或后退游戏时间，按住 Ctrl 加大步幅 |
| F1 | 隐藏界面和自己的手 |
| F2 | 截图保存到 `screenshots` |
| F3 | 查看坐标和帧率 |

在「选项」「控制」的 RTX Remix 分类中调整可绑定按键。默认任何持有者头部入水时明火熄灭，出水重新点亮，水下火把选项可改变它。录制按键仅在相应阶段且没有菜单打开时接管输入。

## 新方块和特效

### 铜信标

这盏可瞄准的暖光灯能照亮墙面、雾气与经过光束的实体。合成格如下，配方书和创造物品栏中均可找到。

| 左 | 中 | 右 |
| --- | --- | --- |
| 铜锭 | 玻璃板 | 铜锭 |
| 玻璃板 | 灯笼 | 玻璃板 |
| 铜锭 | 红石粉 | 铜锭 |

开启作弊后也可执行 `/give @s rtx-remix-renderer:copper_beacon`。可安装在地面、墙壁和天花板，透镜朝向放置者。徒手破坏也能掉落。右键已放置的信标可调方向、动画和红石控制。状态由服务器管理并随存档保存，所有玩家看到相同运动。手持时默认点亮，按 G 切换，与已放置方块的设置互不影响。

### 急流

流动的水会产生泡沫和水雾。`/rtx particles` 同时控制这些效果。

## 观察、时间和天气

开启作弊后，`/gamemode spectator` 可穿过方块且不会被看见，用滚轮调整飞行速度。`/gamemode creative` 可双击跳跃起飞并使用全部方块。`/rtx camera time night` 等不需要作弊权限。原版 `/time set`、`/weather thunder` 需要权限，改变降雨用 `/weather`。潜入水中可检查水体吸收及染色。

## 截图和对照

按 F1 隐藏界面，停止移动几秒让画面收敛，再按 F2。F1 也会隐藏手，需要展示的物品可放地上或物品展示框中。报告问题时先拍一张，执行 `/rtx off`，原地等待重绘再拍一张，最后 `/rtx on` 恢复。按顺序附上两张图片和[问题清单](PLAYING.zh-CN.md#报告问题)。
