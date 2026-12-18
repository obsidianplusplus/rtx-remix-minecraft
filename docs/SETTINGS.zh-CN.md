# 渲染设置

[English](SETTINGS.md) · **简体中文**

从标题页或暂停菜单的「选项」进入 RTX Remix 设置。悬停可查看说明和已覆盖的值。多数控件立即生效，方块光源和方块自发光强度在离开页面时统一重建地形。

## 性能

画质档在首页的 RTX Remix 图形设置里选择。原生菜单接管游戏键鼠，使用关闭按钮或 Alt+X 返回，也可点菜单里的切换按钮。`/rtx preset <name>` 仅临时改变本次会话质量档，适合对比，不会改动页面上的保存值。

光源和实体剔除距离均不能超过 Minecraft 渲染距离。滑块最右是自动跟随。光源剔除先选区块，再按各光源亮度与距离判断是否可见，亮光影响更远。自动视距渐隐不会覆盖优先级更高的地图配置。

后台帧率限制只能下调游戏的最大帧率。选无限制时由游戏决定。基准测试过程不受后台限制。

## 照明

这里调整天光和天空外观、云、方块光源与手持光源。游戏本身关闭云时，无论样式如何都不会显示。快速和高品质使用相同的几何体。

**方块光源** 表格把相关光源归为一行，数值是标准亮度的倍率，最左端表示关闭。右键已放置的铜信标可单独调节。灯笼、海泡菜等依靠表面发光，用材质页的方块自发光强度调节。发光表面不会被直接采样，因此只依靠这类表面的房间可能偏暗。

离开表格时统一提交更改并重建一次已加载地形。表格有独立的重置按钮，照明页的重置不影响它，首页的全部重置则会覆盖它。

**水下火把** 默认关闭。持有者的眼睛没入水中时，普通和灵魂火把的火焰、辉光、照明都会熄灭，出水自动恢复。灯笼保持点亮。开启后火把在水中也燃烧，对所有可见持有者生效。`/rtx heldlights underwater` 切换同一设置。

## 图像与曝光

可调整色调映射和眼睛适应。手动修改或载入保存值后，该选项在本次会话中优先于地图光照配置。材质页的平滑浮雕贴图也遵循此规则。

## 材质

**方块自发光强度** 控制表面发光，独立光源由照明页的表格控制。应用时要重建共享地形材质并重新捕获，因此拖动只暂存数值。

**平滑浮雕贴图** 平滑采样法线和高度图，保留方块颜色纹理的像素外观，减少凹凸与视差深度的色带。默认值取自 Remix 启动时的解析结果，修改立即生效。

## 恢复默认值

每页的恢复默认值只重置本页显示的控件。首页全部重置包括方块光源表。二者确认后立即保存。若调整过图像与曝光或平滑浮雕贴图，重置后重启游戏才能将控制权交回光照配置，因为原生接口只能写入默认值，无法撤回该层的设置。

## 设置来源和优先关系

1. 游戏目录下的 `rtx.conf` 提供基础值。[动态配置](../packaging/rtx-remix/mods/minecraft-logic/README.md)按时间、天气、水下状态、群系和区域渐变。
2. 大部分模组控件直接控制模组。图像与曝光、平滑浮雕贴图一经修改或加载，便会覆盖相应的场景配置，直到重启。
3. 原生菜单另行保存设置。图形设置优先于光照配置。Alt+X 开发者菜单写入的值可能被场景配置或模组用户值挡住。出现 blocked 时可在 **Option Layers** 查看拥有者，选择解除阻止会移除优先级更高的值。

## 设置文件

关闭设置页时写入游戏目录的 `config/rtxremix.json`。仅保存与默认值不同的条目，全部还原时会删除文件。缺失或空文件代表使用默认值，也可备份并删除文件重新开始。

版本不匹配时忽略整份文件，避免按错误含义解释旧值。已删除的选项或超范围数值会单独跳过，在 `logs/latest.log` 给出提示，其余条目仍加载。

## 开发注意事项

`initializeRemix()` 后创建设置注册表，读取与应用函数都绑定到当前渲染管理器。重新初始化渲染器时要重建绑定。`RtxSettingsFactory` 定义控件，`RtxOptionFactory` 适配原版 `SimpleOption`，`RtxSettingsCategoryScreen` 关闭时提交待处理值。

### 滑块延迟

`RtxSetting.deferSliderApply()` 让 `RtxOptionFactory.sliderApplyPolicy` 返回 `applyValueImmediately() == false`。1.21.1 的 `SimpleOption.OptionSliderWidgetImpl` 每次拖动都会把 `timeToApply` 设为当前时间加 600 毫秒，由 `renderWidget` 在停顿后应用。`SliderWidget.onRelease` 本身不提交。分类页关闭还会调用 `OptionListWidget.applyAllPendingValues()`。

因此一次长拖动可能在多次停顿处触发应用。`clouds.vanillaEdgeSmoothness` 和 `clouds.size` 可以这样处理。方块自发光只记录待提交倍率，关闭时由 `BlockTextureManager.commitTerrainEmissionMultiplier()` 判断是否有变化，再由 `MinecraftRuntime.rebuildTerrainForMaterialSettings()` 重建共享材质、捕获地形。该流程和方块光源表分开提交。

普通滑块实时应用，但只有当前值真正改变才触发回调。恢复显示的默认值也可能形成一次写入，运行时仍将它视为用户设置。

### 原生选项

`RtxSettingsFactory.remixBool` 在载入设置文件前调用一次 `GetConfigVariableResolved` 取得布尔选项默认值，之后报告自身写入值。`SetConfigVariable` 要等下一次原生选项更新才解析，点击后立即读回可能得到旧值。页面不会跟踪随后在原生菜单里的修改。开发者菜单可解除覆盖，但模组页面会保留最后一个值直到重启。旧运行时没有某选项时，启动读取失败会隐藏该控件并记录名称。

### 控件宽度

`OptionListWidget` 通常每行两个 150 像素控件，或一个 310 像素控件。普通标签和值可用宽度为 146 像素，98 像素底部按钮可用 94 像素。超宽文本通过 `ClickableWidget.drawScrollableText` 横向滚动，截图时可能只剩一部分。新增控件应在 `SettingsRowWidthTest` 登记最宽值，补齐语言资源中的标签和提示，优先缩短标签。

刷新 `GameOptionsScreen` 时创建新实例。直接调用 `clearAndInit()` 会使持久的 `ThreePartsLayoutWidget` 重复添加列表和深色背景。

另见[游戏内指南](IN_GAME_GUIDE.zh-CN.md)、[资源包](RESOURCE_PACKS.zh-CN.md)、[相机路径](CAMERA_PATHS.zh-CN.md)和[玩家指南](PLAYING.zh-CN.md)。
