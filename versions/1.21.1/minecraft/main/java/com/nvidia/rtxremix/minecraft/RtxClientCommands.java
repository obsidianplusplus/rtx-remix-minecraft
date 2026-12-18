/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.nvidia.rtxremix.minecraft.camera.CameraController;
import com.nvidia.rtxremix.minecraft.camera.CameraPlaybackMode;
import com.nvidia.rtxremix.minecraft.camera.StillShot;
import com.nvidia.rtxremix.minecraft.light.HeldLightState;
import com.nvidia.rtxremix.minecraft.logic.ConfLayerDriver;
import com.nvidia.rtxremix.minecraft.logic.LogicChannels;
import com.nvidia.rtxremix.minecraft.logic.MarkerBlockScanner;
import com.nvidia.rtxremix.minecraft.logic.ZoneDefinition;
import com.nvidia.rtxremix.minecraft.logic.ZonePersistentState;
import com.nvidia.rtxremix.minecraft.logic.ZoneRegistry;
import com.nvidia.rtxremix.minecraft.sky.SkyLightRenderer;
import com.nvidia.rtxremix.minecraft.sky.SkyRenderer;
import com.nvidia.rtxremix.minecraft.terrain.ChunkManager;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 所有加载器共用的客户端 {@code /rtx} 命令树。 */
public final class RtxClientCommands<S> {
    private static final Logger LOGGER = LoggerFactory.getLogger(RtxClientCommands.class);
    private static final String DOCS_SHOT_SET = "docs";

    /** 由加载器提供命令反馈和当前玩家。 */
    public interface SourceAdapter<S> {
        void feedback(S source, Component message);
        LocalPlayer player(S source);
    }

    private final MinecraftClientRuntime runtime;
    private final SourceAdapter<S> sourceAdapter;

    public RtxClientCommands(MinecraftClientRuntime runtime, SourceAdapter<S> sourceAdapter) {
        this.runtime = runtime;
        this.sourceAdapter = sourceAdapter;
    }

    public void register(CommandDispatcher<S> dispatcher) {
        dispatcher.register(literal("rtx")
            .executes(context -> setRendering(context.getSource(), !MinecraftRuntime.isRtxEnabled()))
            .then(literal("on")
                .executes(context -> setRendering(context.getSource(), true)))
            .then(literal("off")
                .executes(context -> setRendering(context.getSource(), false)))
            .then(literal("status")
                .executes(context -> {
                    feedback(context.getSource(), Component.literal("RTX 状态"));
                    feedback(context.getSource(), Component.literal("  总开关：" + switchState(MinecraftRuntime.isRtxEnabled())));
                    feedback(context.getSource(), Component.literal(
                            "  世界：" + featureState(MinecraftRuntime.isWorldEnabled(), isWorldActive())
                            + "，实体：" + featureState(MinecraftRuntime.isEntitiesEnabled(), isEntitiesActive())
                            + "，方块实体：" + featureState(MinecraftRuntime.isBlockEntitiesEnabled(), isBlockEntitiesActive())
                            + "，粒子：" + featureState(MinecraftRuntime.isParticlesEnabled(), isParticlesActive())
                            + "，天空：" + featureState(MinecraftRuntime.isSkyEnabled(), isSkyActive())));
                    feedback(context.getSource(), Component.literal("  天穹：" + switchState(SkyRenderer.isEnabled())
                            + "，天空环境面光源：" + switchState(SkyRenderer.isSkyAmbientRectEnabled())));
                    feedback(context.getSource(), Component.literal(
                            "  手持光源：" + switchState(!HeldLightState.isLocalHeldLightsOff())
                            + "，水下手持火焰："
                            + (HeldLightState.areFlamesAllowedUnderwater() ? "持续燃烧" : "熄灭")));
                    feedback(context.getSource(), Component.literal(
                            "  渲染器：" + (renderer() != null && renderer().isInitialized() ? "已初始化" : "未初始化")));
                    feedback(context.getSource(), Component.literal("  SDK：" + runtime.sdkStatus()));
                    if (renderer() != null && renderer().getChunkManager() != null) {
                        ChunkManager cm = renderer().getChunkManager();
                        feedback(context.getSource(), Component.literal("  已加载区块数：" + cm.getLoadedChunkCount()));
                        feedback(context.getSource(), Component.literal("  常驻地形页数：" + cm.getTerrainDiagnostics().retainedPages()));
                    }
                    if (renderer() != null && renderer().getEntityPass() != null) {
                        feedback(context.getSource(), Component.literal("  实体剔除距离："
                                + renderer().getEntityPass().getEntityCullDistance() + " 个区块"));
                    }
                    if (renderer() != null && renderer().getChunkManager() != null) {
                        feedback(context.getSource(), Component.literal("  光源剔除距离："
                                + renderer().getChunkManager().getLightCullDistance() + " 个区块"
                                + (renderer().getChunkManager().getLightCullDistance() == 0 ? "（跟随视距）" : "")));
                        feedback(context.getSource(), Component.literal("  光源作用距离："
                                + renderer().getChunkManager().getLightReach() + " 格"));
                    }
                    if (renderer() != null && renderer().getLightManager() != null) {
                        feedback(context.getSource(), Component.literal("  生效光源数：" + renderer().getLightManager().getLightCount()));
                    }
                    if (renderer() != null) {
                        feedback(context.getSource(), Component.literal("  视距渐隐：" + renderer().getViewDistanceFade().describe()));
                    }
                    return 1;
                }))
            .then(literal("entities")
                .executes(context -> {
                    setEntitiesEnabled(!MinecraftRuntime.isEntitiesEnabled());
                    feedback(context.getSource(), Component.literal("实体渲染：" + switchState(MinecraftRuntime.isEntitiesEnabled())));
                    return 1;
                }))
            .then(literal("blockentities")
                .executes(context -> {
                    setBlockEntitiesEnabled(!MinecraftRuntime.isBlockEntitiesEnabled());
                    feedback(context.getSource(), Component.literal("方块实体渲染：" + switchState(MinecraftRuntime.isBlockEntitiesEnabled())));
                    return 1;
                }))
            .then(literal("particles")
                .executes(context -> {
                    setParticlesEnabled(!MinecraftRuntime.isParticlesEnabled());
                    feedback(context.getSource(), Component.literal("粒子渲染：" + switchState(MinecraftRuntime.isParticlesEnabled())));
                    return 1;
                }))
            // 主命令只切换本地玩家的手持光源，underwater 子命令控制水下明火。
            .then(literal("heldlights")
                .executes(context -> {
                    boolean off = HeldLightState.toggleLocalHeldLights();
                    feedback(context.getSource(), Component.literal("手持光源：" + switchState(!off)));
                    return 1;
                })
                .then(literal("underwater")
                    .executes(context -> {
                        boolean allowed = !HeldLightState.areFlamesAllowedUnderwater();
                        HeldLightState.setFlamesAllowedUnderwater(allowed);
                        feedback(context.getSource(), Component.literal(
                                "水下手持火焰：" + (allowed ? "持续燃烧" : "熄灭")));
                        return 1;
                    })))
            .then(literal("world")
                .executes(context -> {
                    setWorldEnabled(!MinecraftRuntime.isWorldEnabled());
                    feedback(context.getSource(), Component.literal("世界渲染：" + switchState(MinecraftRuntime.isWorldEnabled())));
                    return 1;
                }))
            .then(literal("skyDomeMult")
                .executes(context -> {
                    feedback(context.getSource(), Component.literal(
                            "天穹亮度倍率：" + SkyRenderer.getSkyDomeMultiplier()));
                    return 1;
                })
                .then(argument("value",
                        FloatArgumentType.floatArg(0.0f))
                    .executes(context -> {
                        float v = FloatArgumentType.getFloat(context, "value");
                        SkyRenderer.setSkyDomeMultiplier(v);
                        feedback(context.getSource(), Component.literal("天穹亮度倍率：" + v));
                        return 1;
                    })))
            .then(literal("sky")
                .executes(context -> {
                    MinecraftRuntime.setSkyEnabled(!MinecraftRuntime.isSkyEnabled());
                    feedback(context.getSource(), Component.literal("天空渲染：" + switchState(MinecraftRuntime.isSkyEnabled())));
                    return 1;
                })
                .then(literal("ambient")
                    .executes(context -> {
                        SkyRenderer.setSkyAmbientRectEnabled(!SkyRenderer.isSkyAmbientRectEnabled());
                        boolean on = SkyRenderer.isSkyAmbientRectEnabled();
                        feedback(context.getSource(), Component.literal("天空环境面光源：" + switchState(on)));
                        return 1;
                    })
                    .then(literal("night")
                        .executes(context -> {
                            feedback(context.getSource(), Component.literal("夜间环境光增强：" + SkyRenderer.getNightAmbientBoost()));
                            return 1;
                        })
                        .then(argument("value",
                                FloatArgumentType.floatArg(0.0f, 10.0f))
                            .executes(context -> {
                                float v = FloatArgumentType.getFloat(context, "value");
                                SkyRenderer.setNightAmbientBoost(v);
                                if (renderer() != null && renderer().getSkyRenderer() != null)
                                    renderer().getSkyRenderer().forceRefresh();
                                feedback(context.getSource(), Component.literal("夜间环境光增强：" + v));
                                return 1;
                            })))
                    .then(literal("day")
                        .executes(context -> {
                            feedback(context.getSource(), Component.literal("白天环境光增强：" + SkyRenderer.getDayAmbientBoost()));
                            return 1;
                        })
                        .then(argument("value",
                                FloatArgumentType.floatArg(0.0f, 5.0f))
                            .executes(context -> {
                                float v = FloatArgumentType.getFloat(context, "value");
                                SkyRenderer.setDayAmbientBoost(v);
                                if (renderer() != null && renderer().getSkyRenderer() != null)
                                    renderer().getSkyRenderer().forceRefresh();
                                feedback(context.getSource(), Component.literal("白天环境光增强：" + v));
                                return 1;
                            }))))
                .then(literal("minimumopacity")
                    .executes(context -> {
                        feedback(context.getSource(), Component.literal("恶劣天气下天体最低可见度：" + SkyRenderer.getMinimumCelestialWeatherVisibility()));
                        return 1;
                    })
                    .then(argument("value",
                            FloatArgumentType.floatArg(0.0f, 1.0f))
                        .executes(context -> {
                            float v = FloatArgumentType.getFloat(context, "value");
                            SkyRenderer.setMinimumCelestialWeatherVisibility(v);
                            if (renderer() != null && renderer().getSkyRenderer() != null)
                                renderer().getSkyRenderer().forceRefresh();
                            runtime.saveSettings();
                            feedback(context.getSource(),
                                    Component.literal("恶劣天气下天体最低可见度：" + v));
                            return 1;
                        })))
                .then(literal("sun")
                    .executes(context -> {
                        feedback(context.getSource(), Component.literal("阳光强度：" + SkyLightRenderer.getSunIntensity()));
                        return 1;
                    })
                    .then(argument("value",
                            FloatArgumentType.floatArg(0.0f, 100.0f))
                        .executes(context -> {
                            float v = FloatArgumentType.getFloat(context, "value");
                            SkyLightRenderer.setSunIntensity(v);
                            if (renderer() != null && renderer().getSkyRenderer() != null)
                                renderer().getSkyRenderer().forceRefresh();
                            feedback(context.getSource(), Component.literal("阳光强度：" + v));
                            return 1;
                        })))
                .then(literal("moon")
                    .executes(context -> {
                        feedback(context.getSource(), Component.literal("月光强度：" + SkyLightRenderer.getMoonIntensity()));
                        return 1;
                    })
                    .then(argument("value",
                            FloatArgumentType.floatArg(0.0f, 10.0f))
                        .executes(context -> {
                            float v = FloatArgumentType.getFloat(context, "value");
                            SkyLightRenderer.setMoonIntensity(v);
                            if (renderer() != null && renderer().getSkyRenderer() != null)
                                renderer().getSkyRenderer().forceRefresh();
                            feedback(context.getSource(), Component.literal("月光强度：" + v));
                            return 1;
                        }))))
            .then(literal("culldistance")
                .executes(context -> {
                    if (renderer() != null && renderer().getChunkManager() != null) {
                        int light = renderer().getChunkManager().getLightCullDistance();
                        feedback(context.getSource(), Component.literal("光源剔除距离：" + light + " 个区块" + (light == 0 ? "（跟随视距）" : "")));
                        if (renderer().getEntityPass() != null) {
                            int entity = renderer().getEntityPass().getEntityCullDistance();
                            feedback(context.getSource(), Component.literal("实体剔除距离：" + entity + " 个区块" + (entity == 0 ? "（跟随视距）" : "")));
                        }
                        feedback(context.getSource(), Component.literal("光源作用距离："
                                + renderer().getChunkManager().getLightReach() + " 格（火把照明上限）"));
                    } else {
                        feedback(context.getSource(), Component.literal("区块管理器不可用。"));
                    }
                    return 1;
                })
                .then(literal("light")
                    .then(argument("chunks",
                            IntegerArgumentType.integer(0, 32))
                        .executes(context -> {
                            int n = IntegerArgumentType.getInteger(context, "chunks");
                            if (renderer() != null && renderer().getChunkManager() != null) {
                                renderer().getChunkManager().setLightCullDistance(n);
                                feedback(context.getSource(), Component.literal("光源剔除距离已设为 " + n + " 个区块" + (n == 0 ? "（跟随视距）" : "")));
                            } else {
                                feedback(context.getSource(), Component.literal("区块管理器不可用。"));
                            }
                            return 1;
                        })))
                .then(literal("entity")
                    .then(argument("chunks",
                            IntegerArgumentType.integer(0, 32))
                        .executes(context -> {
                            int n = IntegerArgumentType.getInteger(context, "chunks");
                            if (renderer() != null && renderer().getEntityPass() != null) {
                                renderer().getEntityPass().setEntityCullDistance(n);
                                feedback(context.getSource(), Component.literal("实体剔除距离已设为 " + n + " 个区块" + (n == 0 ? "（跟随视距）" : "")));
                            } else {
                                feedback(context.getSource(), Component.literal("实体渲染器不可用。"));
                            }
                            return 1;
                        })))
                .then(literal("reach")
                    .then(argument("blocks",
                            IntegerArgumentType.integer(
                                    ChunkManager.MIN_LIGHT_REACH_BLOCKS, ChunkManager.MAX_LIGHT_REACH_BLOCKS))
                        .executes(context -> {
                            int n = IntegerArgumentType.getInteger(context, "blocks");
                            if (renderer() != null && renderer().getChunkManager() != null) {
                                renderer().getChunkManager().setLightReach(n);
                                feedback(context.getSource(), Component.literal("光源作用距离已设为 " + n + " 格"));
                            } else {
                                feedback(context.getSource(), Component.literal("区块管理器不可用。"));
                            }
                            return 1;
                        }))))
            .then(literal("lights")
                .executes(context -> {
                    if (renderer() == null || renderer().getChunkManager() == null) {
                        feedback(context.getSource(), Component.literal("区块管理器不可用。"));
                        return 1;
                    }
                    List<ChunkManager.LightRuleStats> stats =
                            renderer().getChunkManager().lightStatsByRule();
                    int total = 0, drawn = 0;
                    for (ChunkManager.LightRuleStats s : stats) {
                        total += s.total();
                        drawn += s.drawn();
                    }
                    feedback(context.getSource(), Component.literal(
                            "地形光源：已绘制 " + drawn + " / " + total));
                    for (ChunkManager.LightRuleStats s : stats) {
                        String ruleId = s.ruleId();
                        int separator = ruleId.indexOf(':');
                        String rulePath = separator >= 0
                                ? ruleId.substring(separator + 1)
                                : ruleId;
                        feedback(context.getSource(), Component.literal(
                                "  " + rulePath + ": "
                                        + s.drawn() + " / " + s.total()));
                    }
                    return 1;
                }))
            .then(literal("preset")
                .executes(context -> {
                    feedback(context.getSource(), Component.literal(
                            "可用预设：" + String.join(", ", QualityPreset.ids())
                                    + "。画质预设仅在本次游戏中生效。"));
                    return 1;
                })
                .then(argument("name",
                        StringArgumentType.word())
                    .suggests((context, builder) -> {
                        for (String name : QualityPreset.ids()) {
                            builder.suggest(name);
                        }
                        return builder.buildFuture();
                    })
                    .executes(context -> {
                        String name = StringArgumentType
                                .getString(context, "name");
                        feedback(context.getSource(), applyQualityPreset(name));
                        return 1;
                    })))
            .then(literal("viewdistance")
                .executes(context -> {
                    if (renderer() != null) {
                        feedback(context.getSource(), Component.literal("视距渐隐：" + renderer().getViewDistanceFade().describe()));
                    } else {
                        feedback(context.getSource(), Component.literal("渲染器不可用。"));
                    }
                    return 1;
                })
                .then(literal("auto")
                    .executes(context -> {
                        if (renderer() != null) {
                            boolean on = !renderer().getViewDistanceFade().isAuto();
                            renderer().setViewDistanceFadeAuto(on);
                            feedback(context.getSource(), Component.literal("视距渐隐：" + renderer().getViewDistanceFade().describe()));
                        }
                        return 1;
                    })
                    .then(literal("on")
                        .executes(context -> {
                            if (renderer() != null) {
                                renderer().setViewDistanceFadeAuto(true);
                                feedback(context.getSource(), Component.literal("视距渐隐：" + renderer().getViewDistanceFade().describe()));
                            }
                            return 1;
                        }))
                    .then(literal("off")
                        .executes(context -> {
                            if (renderer() != null) {
                                renderer().setViewDistanceFadeAuto(false);
                                feedback(context.getSource(), Component.literal("视距渐隐：" + renderer().getViewDistanceFade().describe()));
                            }
                            return 1;
                        }))))
            .then(literal("reload")
                .executes(context -> {
                    if (MinecraftRuntime.rebuildLoadedTerrain()) {
                        feedback(context.getSource(), Component.literal("地形已清空，正在重新采集已构建的区块段。"));
                    } else {
                        feedback(context.getSource(), Component.literal("Remix 世界渲染未启用，无需重新加载。"));
                    }
                    return 1;
                }))
            .then(sssCommand())
            .then(zoneCommand())
            .then(literal("conf")
                .then(literal("reload")
                    .executes(context -> {
                        // 获取配置层时才解析文件。先释放再获取即可重读磁盘并重新扫描区域目录。
                        ConfLayerDriver driver = renderer() != null ? renderer().getConfLayerDriver() : null;
                        if (driver == null) {
                            feedback(context.getSource(), Component.literal(
                                    "Remix 渲染器尚未初始化，配置层不可用。"));
                            return 1;
                        }
                        if (driver.reload()) {
                            feedback(context.getSource(), Component.literal(
                                    "已重新加载配置层并重新扫描区域，配置更改已生效。"));
                        } else if (driver.isActive()) {
                            // 仅画质预设加载失败时，reload() 也返回失败，其他配置层仍然生效。
                            feedback(context.getSource(), Component.literal(
                                    "已重新加载配置层，所选画质预设加载失败。详情见日志。"));
                        } else {
                            feedback(context.getSource(), Component.literal(
                                    "配置层重新加载失败，已停用配置层。详情见日志。"));
                        }
                        return 1;
                    }))
                .then(literal("status")
                    // 默认只显示摘要、强度非零和加载失败的配置层，all 列出所有配置层。
                    .executes(context -> sendConfStatus(context.getSource(), false))
                    .then(literal("all")
                        .executes(context -> sendConfStatus(context.getSource(), true)))))
            .then(literal("water")
                .executes(context -> {
                    BlockTextureManager textureManager = getTextureManager();
                    if (textureManager == null) {
                        feedback(context.getSource(), Component.literal("水面材质不可用。"));
                        return 0;
                    }
                    sendWaterStatus(context.getSource(), textureManager);
                    return 1;
                })
                .then(literal("ior")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (textureManager == null) {
                            feedback(context.getSource(), Component.literal("水面材质不可用。"));
                            return 0;
                        }
                        feedback(context.getSource(), Component.literal("水的折射率：" + textureManager.getWaterIor()));
                        return 1;
                    })
                    .then(argument("value",
                        FloatArgumentType.floatArg(1.0f, 5.0f))
                        .executes(context -> {
                            float value = FloatArgumentType.getFloat(context, "value");
                            return updateWaterSetting(context.getSource(),
                                    manager -> manager.updateWaterIor(value),
                                    "水的折射率已设为 " + value);
                        })))
                .then(literal("distance")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (textureManager == null) {
                            feedback(context.getSource(), Component.literal("水面材质不可用。"));
                            return 0;
                        }
                        feedback(context.getSource(), Component.literal(
                            "水的透射距离：" + textureManager.getWaterTransmittanceDistance()));
                        return 1;
                    })
                    .then(argument("value",
                        FloatArgumentType.floatArg(0.001f, 1000.0f))
                        .executes(context -> {
                            float value = FloatArgumentType.getFloat(context, "value");
                            return updateWaterSetting(context.getSource(),
                                    manager -> manager.updateWaterTransmittanceDistance(value),
                                    "水的透射距离已设为 " + value);
                        })))
                .then(literal("color")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (textureManager == null) {
                            feedback(context.getSource(), Component.literal("水面材质不可用。"));
                            return 0;
                        }
                        feedback(context.getSource(), Component.literal("水的透射颜色："
                            + textureManager.getWaterTransmittanceR() + ", "
                            + textureManager.getWaterTransmittanceG() + ", "
                            + textureManager.getWaterTransmittanceB()));
                        return 1;
                    })
                    .then(argument("r",
                        FloatArgumentType.floatArg(0.0f, 10.0f))
                        .then(argument("g",
                            FloatArgumentType.floatArg(0.0f, 10.0f))
                            .then(argument("b",
                                FloatArgumentType.floatArg(0.0f, 10.0f))
                                .executes(context -> {
                                    float r = FloatArgumentType.getFloat(context, "r");
                                    float g = FloatArgumentType.getFloat(context, "g");
                                    float b = FloatArgumentType.getFloat(context, "b");
                                    return updateWaterSetting(context.getSource(),
                                            manager -> manager.updateWaterTransmittanceColor(r, g, b),
                                            "水的透射颜色已设为 " + r + ", " + g + ", " + b);
                                }))))))
        );

        dispatcher.register(literal("rtx")
            .then(benchmarkCommand())
            .then(cameraCommand())
            .then(shotCommand())
        );
    }


    static Component renderingStatus(boolean requested) {
        boolean enabled = MinecraftRuntime.isRtxEnabled();
        if (requested && !enabled) {
            return Component.literal("RTX 渲染器不可用，当前使用原版渲染。请检查显卡和游戏日志。");
        }
        return Component.literal("RTX 渲染：" + switchState(enabled));
    }

    private static String switchState(boolean enabled) {
        return enabled ? "开启" : "关闭";
    }

    private static String featureState(boolean enabled, boolean active) {
        return switchState(enabled) + (active ? "（生效）" : "（未生效）");
    }

    private RemixRenderer renderer() {
        return runtime.renderer();
    }

    private void feedback(S source, Component message) {
        sourceAdapter.feedback(source, message);
    }

    private LiteralArgumentBuilder<S> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private <T> RequiredArgumentBuilder<S, T> argument(String name, ArgumentType<T> type) {
        return RequiredArgumentBuilder.argument(name, type);
    }

    private int setRendering(S source, boolean enabled) {
        runtime.setRtxEnabled(enabled);
        feedback(source, renderingStatus(enabled));
        return MinecraftRuntime.isRtxEnabled() == enabled ? 1 : 0;
    }

    private void setEntitiesEnabled(boolean value) {
        publishFeatures(
                value,
                MinecraftRuntime.isWorldEnabled(),
                MinecraftRuntime.isBlockEntitiesEnabled(),
                MinecraftRuntime.isParticlesEnabled());
    }

    private void setWorldEnabled(boolean value) {
        publishFeatures(
                MinecraftRuntime.isEntitiesEnabled(),
                value,
                MinecraftRuntime.isBlockEntitiesEnabled(),
                MinecraftRuntime.isParticlesEnabled());
    }

    private void setBlockEntitiesEnabled(boolean value) {
        publishFeatures(
                MinecraftRuntime.isEntitiesEnabled(),
                MinecraftRuntime.isWorldEnabled(),
                value,
                MinecraftRuntime.isParticlesEnabled());
    }

    private void setParticlesEnabled(boolean value) {
        publishFeatures(
                MinecraftRuntime.isEntitiesEnabled(),
                MinecraftRuntime.isWorldEnabled(),
                MinecraftRuntime.isBlockEntitiesEnabled(),
                value);
    }

    private void publishFeatures(boolean entities, boolean world, boolean blockEntities, boolean particles) {
        MinecraftRuntime.publishFeatureState(
                MinecraftRuntime.isRtxEnabled(), entities, world, MinecraftRuntime.isSkyEnabled(),
                blockEntities, particles, MinecraftRuntime.isFirstPersonSmokeEnabled());
    }

    private boolean isWorldActive() { return MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isWorldEnabled(); }
    private boolean isEntitiesActive() { return MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isEntitiesEnabled(); }
    private boolean isBlockEntitiesActive() { return MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isBlockEntitiesEnabled(); }
    private boolean isParticlesActive() { return MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isParticlesEnabled(); }
    private boolean isSkyActive() { return MinecraftRuntime.isRtxEnabled() && MinecraftRuntime.isSkyEnabled(); }

    private Component applyQualityPreset(String name) {
        Optional<QualityPreset> preset = QualityPreset.byId(name);
        if (preset.isEmpty()) {
            return Component.literal("找不到预设“" + name + "”。可用预设：" + String.join(", ", QualityPreset.ids()));
        }
        RemixRenderer renderer = renderer();
        if (renderer == null || renderer.getRemixApi() == null) {
            return Component.literal("Remix 运行时不可用，未能应用预设“" + name + "”。");
        }
        preset.get().writeTo(renderer.getRemixApi()::setConfigVariable);
        return Component.literal("已在本次游戏中应用 Remix 画质预设“" + name + "”。");
    }

    /**
     * 默认使用 {@link ConfLayerDriver#formatStatusSummary} 限制聊天栏输出行数。
     * 只有明确指定 all 时才完整列出所有配置层。
     */
    private int sendConfStatus(S source,
                               boolean all) {
        ConfLayerDriver driver = renderer() != null ? renderer().getConfLayerDriver() : null;
        if (driver == null) {
            feedback(source, Component.literal(
                    "Remix 渲染器尚未初始化，配置层不可用。"));
            return 1;
        }
        if (!driver.isActive()) {
            feedback(source, Component.literal(
                    "配置层加载失败，已停用。请运行 /rtx conf reload 重试。"));
            return 1;
        }
        List<ConfLayerDriver.LayerStatus> layers = driver.snapshot();
        if (all) {
            int active = 0;
            int idle = 0;
            int unacquired = 0;
            for (ConfLayerDriver.LayerStatus layer : layers) {
                if (!layer.acquired()) {
                    unacquired++;
                } else if (layer.strength() > 0.0f) {
                    active++;
                } else {
                    idle++;
                }
                feedback(source, Component.literal("  " + layer.name() + " = "
                        + (layer.acquired() ? String.valueOf(layer.strength()) : "加载失败（见日志）")));
            }
            feedback(source, Component.literal(String.format("配置层：%d 个生效，%d 个空闲，%d 个加载失败",
                    active, idle, unacquired)));
        } else {
            // 摘要、限量显示的生效配置层和一行失败信息，合计最多 12 行。
            for (String line : ConfLayerDriver.formatStatusSummary(layers)) {
                feedback(source, Component.literal(line));
            }
        }
        return 1;
    }


    /** 在内置服务器上排队保存区域。返回 false 表示当前连接到远程服务器。 */
    private boolean saveZoneToCurrentWorld(ZoneDefinition zone,
                                                   Consumer<Boolean> completion) {
        Minecraft client = Minecraft.getInstance();
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null) {
            return false;
        }
        try {
            server.execute(() -> {
                boolean succeeded = true;
                try {
                    // 仅在保存新定义时为没有区域数据的世界创建存储。
                    ZonePersistentState.getOrCreate(server).put(zone);
                } catch (RuntimeException e) {
                    succeeded = false;
                    LOGGER.error("Failed to save RTX Remix zone '{}'", zone.name(), e);
                }
                boolean result = succeeded;
                client.execute(() -> {
                    if (client.getSingleplayerServer() == server) {
                        completion.accept(result);
                    }
                });
            });
        } catch (RuntimeException e) {
            LOGGER.error("Failed to queue save for RTX Remix zone '{}'", zone.name(), e);
            completion.accept(false);
        }
        return true;
    }

    /** 在内置服务器上排队删除区域。返回 false 表示当前连接到远程服务器。 */
    private boolean removeZoneFromCurrentWorld(String name,
                                                       Consumer<Boolean> completion) {
        Minecraft client = Minecraft.getInstance();
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null) {
            return false;
        }
        try {
            server.execute(() -> {
                boolean succeeded = true;
                try {
                    // 没有已保存的区域数据时，删除操作不应创建空存储。
                    ZonePersistentState state = ZonePersistentState.getIfPresent(server);
                    if (state != null) {
                        state.remove(name);
                    }
                } catch (RuntimeException e) {
                    succeeded = false;
                    LOGGER.error("Failed to remove saved RTX Remix zone '{}'", name, e);
                }
                boolean result = succeeded;
                client.execute(() -> {
                    if (client.getSingleplayerServer() == server) {
                        completion.accept(result);
                    }
                });
            });
        } catch (RuntimeException e) {
            LOGGER.error("Failed to queue removal of saved RTX Remix zone '{}'", name, e);
            completion.accept(false);
        }
        return true;
    }


    private LiteralArgumentBuilder<
            S> zoneCommand() {
        return literal("zone")
            // 球形区域默认内半径 10、外半径 30，长方体区域的 --fade 默认值为 20。
            .then(literal("define")
                .then(argument("spec",
                        StringArgumentType.greedyString())
                    .executes(context -> {
                        if (renderer() == null) {
                            feedback(context.getSource(), Component.literal("Remix 渲染器不可用。"));
                            return 1;
                        }
                        ConfLayerDriver defineDriver = renderer().getConfLayerDriver();
                        if (defineDriver == null || !defineDriver.isActive()) {
                            feedback(context.getSource(), Component.literal(
                                "配置层加载失败，已停用混合。"
                                + "请查看 /rtx conf status 和日志，或运行 /rtx conf reload 重试。"));
                            return 1;
                        }
                        LocalPlayer player = sourceAdapter.player(context.getSource());
                        if (player == null) {
                            feedback(context.getSource(), Component.literal("玩家不可用。"));
                            return 1;
                        }
                        String spec = "rtx zone define "
                                + StringArgumentType.getString(context, "spec");
                        try {
                            ZoneDefinition zone = ZoneDefinition.parse(spec, player.getX(), player.getY(), player.getZ());
                            ZoneRegistry activeRegistry = renderer().getZoneRegistry();
                            activeRegistry.put(zone);
                            boolean savedToWorld = saveZoneToCurrentWorld(zone, succeeded -> {
                                // 进入世界时的快照可能仍在队列中。服务器任务完成后重放本次修改，避免旧快照覆盖新区域。
                                if (renderer() != null && renderer().getZoneRegistry() == activeRegistry) {
                                    activeRegistry.put(zone);
                                }
                                feedback(context.getSource(), Component.literal(succeeded
                                    ? "已将区域“" + zone.name() + "”保存到当前单人世界，通道：" + zone.channel()
                                    : "区域“" + zone.name() + "”已生效，保存失败。详情见日志。"));
                            });
                            if (!savedToWorld) {
                                feedback(context.getSource(), Component.literal(
                                    "区域“" + zone.name() + "”（通道：" + zone.channel()
                                    + "）仅在本次多人游戏中对本地玩家生效，不会保存或同步。"));
                            }
                            if (spec.contains("--center") || spec.contains("--box")) {
                                feedback(context.getSource(), Component.literal(
                                    "这条区域定义也可以用作命令方块标记。"));
                            } else {
                                feedback(context.getSource(), Component.literal(String.format(
                                    "区域以你的位置（%.1f %.1f %.1f）为中心。"
                                    + "粘贴到命令方块前请添加 --center 坐标，否则将以命令方块的位置为中心。",
                                    player.getX(), player.getY(), player.getZ())));
                            }
                            if (zone.usedDefaultRadii()) {
                                feedback(context.getSource(), Component.literal(String.format(
                                    "默认内半径 %.1f，外半径 %.1f。可用 --inner 和 --outer 调整。",
                                    zone.innerRadius(), zone.outerRadius())));
                            } else if (zone.usedDefaultFade()) {
                                feedback(context.getSource(), Component.literal(String.format(
                                    "默认渐隐距离 %.1f。可用 --fade 调整。", zone.fade())));
                            }
                            if (!defineDriver.hasAcquiredLayer(zone.channel())) {
                                feedback(context.getSource(), Component.literal(noConfHint(zone.channel())));
                            }
                        } catch (IllegalArgumentException e) {
                            feedback(context.getSource(), Component.literal("区域定义无效：" + e.getMessage()));
                        }
                        return 1;
                    })))
            .then(literal("list")
                .executes(context -> {
                    if (renderer() == null) {
                        feedback(context.getSource(), Component.literal("Remix 渲染器不可用。"));
                        return 1;
                    }
                    Collection<ZoneDefinition> zones = renderer().getZoneRegistry().zones();
                    feedback(context.getSource(), Component.literal("区域数：" + zones.size()));
                    for (ZoneDefinition zone : zones) {
                        feedback(context.getSource(), Component.literal("  " + zone.name() + " -> " + zone.channel()));
                    }
                    return 1;
                }))
            .then(literal("remove")
                .then(argument("name",
                        StringArgumentType.word())
                    .executes(context -> {
                        if (renderer() == null) {
                            feedback(context.getSource(), Component.literal("Remix 渲染器不可用。"));
                            return 1;
                        }
                        String name = StringArgumentType.getString(context, "name");
                        ZoneRegistry activeRegistry = renderer().getZoneRegistry();
                        boolean removed = activeRegistry.remove(name);
                        boolean removedFromWorld = removeZoneFromCurrentWorld(name, succeeded -> {
                            // 与定义区域时相同，避免旧快照恢复刚刚删除的区域。
                            if (renderer() != null && renderer().getZoneRegistry() == activeRegistry) {
                                activeRegistry.remove(name);
                            }
                            String message;
                            if (!succeeded) {
                                message = "已在本地删除区域“" + name + "”，更新世界存档失败。详情见日志。";
                            } else if (removed) {
                                message = "已从当前单人世界删除区域“" + name + "”。";
                            } else {
                                message = "没有名为“" + name + "”的生效区域，已清除存档中的对应定义。";
                            }
                            feedback(context.getSource(), Component.literal(message));
                        });
                        if (!removedFromWorld) {
                            feedback(context.getSource(), Component.literal(removed
                                    ? "已删除本次游戏的本地区域“" + name + "”。"
                                    : "本次游戏没有名为“" + name + "”的本地区域。"));
                        }
                        return 1;
                    })))
            .then(literal("rescan")
                .executes(context -> {
                    if (renderer() == null) {
                        feedback(context.getSource(), Component.literal("Remix 渲染器不可用。"));
                        return 1;
                    }
                    MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
                    if (server == null) {
                        feedback(context.getSource(), Component.literal("仅能在单人游戏的内置服务器中重新扫描。"));
                        return 1;
                    }
                    feedback(context.getSource(), Component.literal("正在已加载的区块中重新扫描区域命令方块，结果会写入日志。"));
                    MarkerBlockScanner.rescan(server, renderer().getZoneRegistry());
                    return 1;
                }))
            .then(literal("status")
                .executes(context -> {
                    if (renderer() == null) {
                        feedback(context.getSource(), Component.literal("Remix 渲染器不可用。"));
                        return 1;
                    }
                    Collection<ZoneDefinition> zones = renderer().getZoneRegistry().zones();
                    feedback(context.getSource(), Component.literal("区域数：" + zones.size()));
                    LocalPlayer player = sourceAdapter.player(context.getSource());
                    ConfLayerDriver statusDriver = renderer().getConfLayerDriver();
                    for (ZoneDefinition zone : zones) {
                        List<String> notes = new ArrayList<>();
                        if (player != null) {
                            notes.add(String.format("当前位置的权重为 %.3f",
                                zone.weight(player.getX(), player.getY(), player.getZ())));
                        }
                        // 区域配置层按文件名发现，标出尚无对应配置文件的通道。
                        if (statusDriver != null && statusDriver.isActive()
                                && !statusDriver.hasAcquiredLayer(zone.channel())) {
                            notes.add(noConfHint(zone.channel()));
                        }
                        String line = "  " + zone.name() + " -> " + zone.channel()
                            + (notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")");
                        feedback(context.getSource(), Component.literal(line));
                    }
                    feedback(context.getSource(), Component.literal("查看配置层强度请运行 /rtx conf status"));
                    return 1;
                }));
    }


    /** 提示玩家如何为尚未加载的区域通道创建配置文件。 */
    private String noConfHint(String channel) {
        if (channel.startsWith(LogicChannels.ZONE_PREFIX)) {
            String stem = channel.substring(LogicChannels.ZONE_PREFIX.length());
            return "缺少配置。请在模组的 confs/（共享配置）或世界的 <world>/rtx-remix/confs/（地图专用）下"
                    + "创建 zones/" + stem + ".conf，再运行 /rtx conf reload";
        }
        return "以下通道缺少配置层：" + channel;
    }

    private LiteralArgumentBuilder<
            S> sssCommand() {
        return literal("sss")
            .executes(context -> {
                BlockTextureManager textureManager = getTextureManager();
                if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                sendCutoutSssStatus(context.getSource(), textureManager);
                return 1;
            })
            .then(literal("cutout")
                .executes(context -> {
                    BlockTextureManager textureManager = getTextureManager();
                    if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                    sendCutoutSssStatus(context.getSource(), textureManager);
                    return 1;
                })
                .then(literal("transmissionDistance")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                        feedback(context.getSource(), Component.literal("镂空材质次表面散射透射距离："
                                + textureManager.getCutoutSssTransmissionDistance()));
                        return 1;
                    })
                    .then(argument("value",
                            FloatArgumentType.floatArg(0.0001f, 1000.0f))
                        .executes(context -> {
                            float value = FloatArgumentType.getFloat(context, "value");
                            return updateCutoutSssSetting(context.getSource(),
                                    textureManager -> textureManager.updateCutoutSssTransmissionDistance(value),
                                    "镂空材质次表面散射透射距离已设为 " + value);
                        })))
                .then(literal("anisotropy")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                        feedback(context.getSource(), Component.literal("镂空材质次表面散射各向异性："
                                + textureManager.getCutoutSssAnisotropy()));
                        return 1;
                    })
                    .then(argument("value",
                            FloatArgumentType.floatArg(-1.0f, 1.0f))
                        .executes(context -> {
                            float value = FloatArgumentType.getFloat(context, "value");
                            return updateCutoutSssSetting(context.getSource(),
                                    textureManager -> textureManager.updateCutoutSssAnisotropy(value),
                                    "镂空材质次表面散射各向异性已设为 " + value);
                        })))
                .then(literal("albedo")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                        feedback(context.getSource(), Component.literal("镂空材质次表面散射备用反照率："
                                + textureManager.getCutoutSssAlbedoR() + ", "
                                + textureManager.getCutoutSssAlbedoG() + ", "
                                + textureManager.getCutoutSssAlbedoB()));
                        return 1;
                    })
                    .then(argument("r",
                            FloatArgumentType.floatArg(0.0f, 1.0f))
                        .then(argument("g",
                                FloatArgumentType.floatArg(0.0f, 1.0f))
                            .then(argument("b",
                                    FloatArgumentType.floatArg(0.0f, 1.0f))
                                .executes(context -> {
                                    float r = FloatArgumentType.getFloat(context, "r");
                                    float g = FloatArgumentType.getFloat(context, "g");
                                    float b = FloatArgumentType.getFloat(context, "b");
                                    return updateCutoutSssSetting(context.getSource(),
                                            textureManager -> textureManager.updateCutoutSssAlbedo(r, g, b),
                                            "镂空材质次表面散射备用反照率已设为 " + r + ", " + g + ", " + b);
                                })))))
                .then(literal("albedoTexture")
                    .executes(context -> {
                        BlockTextureManager textureManager = getTextureManager();
                        if (!isCutoutSssAvailable(context.getSource(), textureManager)) return 0;
                        feedback(context.getSource(), Component.literal("镂空材质次表面散射反照率贴图："
                                + switchState(textureManager.isCutoutSssAlbedoTextureEnabled())));
                        return 1;
                    })
                    .then(literal("on")
                        .executes(context -> updateCutoutSssSetting(context.getSource(),
                                textureManager -> textureManager.updateCutoutSssAlbedoTextureEnabled(true),
                                "已启用镂空材质次表面散射反照率贴图")))
                    .then(literal("off")
                        .executes(context -> updateCutoutSssSetting(context.getSource(),
                                textureManager -> textureManager.updateCutoutSssAlbedoTextureEnabled(false),
                                "已停用镂空材质次表面散射反照率贴图")))
                    .then(argument("enabled",
                            BoolArgumentType.bool())
                        .executes(context -> {
                            boolean enabled = BoolArgumentType.getBool(
                                    context, "enabled");
                            return updateCutoutSssSetting(context.getSource(),
                                    textureManager -> textureManager.updateCutoutSssAlbedoTextureEnabled(enabled),
                                    "镂空材质次表面散射反照率贴图：" + switchState(enabled));
                        })))
                .then(literal("reset")
                    .executes(context -> updateCutoutSssSetting(context.getSource(),
                            BlockTextureManager::resetCutoutSss,
                            "已重置镂空材质次表面散射设置"))));
    }

    private boolean isCutoutSssAvailable(
            S source,
            BlockTextureManager textureManager) {
        if (textureManager == null || !textureManager.isInitialized()) {
            feedback(source, Component.literal("镂空次表面散射材质不可用。"));
            return false;
        }
        return true;
    }

    private int updateCutoutSssSetting(
            S source,
            Function<BlockTextureManager, Boolean> updater,
            String successMessage) {
        BlockTextureManager textureManager = getTextureManager();
        if (!isCutoutSssAvailable(source, textureManager)) return 0;

        boolean hadActiveAtlasMaterial = textureManager.hasCutoutSssAtlasMaterial();
        if (hadActiveAtlasMaterial) {
            clearTerrainForMaterialRebuild();
        }

        boolean rebuilt = Boolean.TRUE.equals(updater.apply(textureManager));
        if (hadActiveAtlasMaterial && !rebuilt) {
            feedback(source, Component.literal("无法重建当前的镂空次表面散射材质。"));
            return 0;
        }
        if (rebuilt) {
            requestTerrainRebuildForMaterialChange();
        }

        feedback(source, Component.literal(successMessage + (rebuilt
                ? "（已请求重建地形）"
                : "（当前未使用镂空次表面散射图集材质）")));
        return 1;
    }

    private int updateWaterSetting(
            S source,
            Function<BlockTextureManager, Boolean> updater,
            String successMessage) {
        BlockTextureManager textureManager = getTextureManager();
        if (textureManager == null) {
            feedback(source, Component.literal("水面材质不可用。"));
            return 0;
        }

        clearTerrainForMaterialRebuild();

        boolean rebuilt = Boolean.TRUE.equals(updater.apply(textureManager));
        if (!rebuilt) {
            feedback(source, Component.literal("水面材质重建失败。"));
            return 0;
        }

        requestTerrainRebuildForMaterialChange();
        feedback(source, Component.literal(successMessage + "（已请求重建地形）"));
        return 1;
    }

    private void clearTerrainForMaterialRebuild() {
        if (renderer() != null && renderer().getChunkManager() != null) {
            renderer().getChunkManager().clear();
        }
    }


    private void requestTerrainRebuildForMaterialChange() {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.levelRenderer != null) {
            LongSet built = MinecraftRuntime.builtSections(client);
            client.levelRenderer.allChanged();
            MinecraftRuntime.recaptureTerrainForRemix(client, built);
        }
    }


    private LiteralArgumentBuilder<
            S> benchmarkCommand() {
        return literal("benchmark")
            .executes(context -> {
                if (renderer() != null && renderer().getBenchmarkController() != null) {
                    feedback(context.getSource(),
                            Component.literal(renderer().getBenchmarkController().start()));
                }
                return 1;
            })
            .then(literal("stop")
                .executes(context -> {
                    if (renderer() != null && renderer().getBenchmarkController() != null) {
                        renderer().getBenchmarkController().stop(renderer().getPerfTimer());
                        feedback(context.getSource(), Component.literal("基准测试已停止。"));
                    }
                    return 1;
                }))
            .then(literal("status")
                .executes(context -> {
                    if (renderer() != null && renderer().getBenchmarkController() != null) {
                        feedback(context.getSource(),
                            Component.literal("基准测试：" + renderer().getBenchmarkController().getStatus()
                                + " | 目标：" + renderer().getBenchmarkController().getTargetStatus()));
                    }
                    return 1;
                }));
    }

    LiteralArgumentBuilder<
            S> cameraCommand() {
        return literal("camera")
            .executes(context -> cameraStatus(context.getSource()))
            .then(literal("record")
                .then(argument("name",
                        StringArgumentType.word())
                    .executes(context -> {
                        String name = StringArgumentType.getString(context, "name");
                        CameraController controller = getCameraControllerForCommand(context.getSource());
                        if (controller == null) return 0;
                        feedback(context.getSource(), Component.literal(controller.arm(name)));
                        return 1;
                    })))
            .then(literal("play")
                .then(argument("name",
                        StringArgumentType.word())
                    .executes(context -> playCamera(
                            context.getSource(),
                            StringArgumentType.getString(context, "name"),
                            CameraPlaybackMode.TIME
                    ))
                    .then(literal("time")
                        .executes(context -> playCamera(
                                context.getSource(),
                                StringArgumentType.getString(context, "name"),
                                CameraPlaybackMode.TIME
                        )))
                    .then(literal("fixed-60")
                        .executes(context -> playCamera(
                                context.getSource(),
                                StringArgumentType.getString(context, "name"),
                                CameraPlaybackMode.FIXED_60
                        )))))
            .then(literal("seek")
                .then(argument("seconds",
                        DoubleArgumentType.doubleArg(0.0))
                    .executes(context -> {
                        double seconds = DoubleArgumentType.getDouble(
                                context, "seconds");
                        CameraController controller = getCameraControllerForCommand(context.getSource());
                        if (controller == null) return 0;
                        feedback(context.getSource(), Component.literal(
                                controller.seek(Math.round(seconds * 1_000.0))));
                        return 1;
                    }))
                .then(argument("name",
                        StringArgumentType.word())
                    .then(argument("seconds",
                            DoubleArgumentType.doubleArg(0.0))
                        .executes(context -> {
                            String name = StringArgumentType.getString(
                                    context, "name");
                            double seconds = DoubleArgumentType.getDouble(
                                    context, "seconds");
                            CameraController controller = getCameraControllerForCommand(context.getSource());
                            if (controller == null) return 0;
                            feedback(context.getSource(), Component.literal(
                                    controller.seek(name, Math.round(seconds * 1_000.0))));
                            return 1;
                        }))))
            .then(literal("pause")
                .executes(context -> {
                    CameraController controller = getCameraControllerForCommand(context.getSource());
                    if (controller == null) return 0;
                    feedback(context.getSource(), Component.literal(controller.pause()));
                    return 1;
                }))
            .then(literal("resume")
                .executes(context -> {
                    CameraController controller = getCameraControllerForCommand(context.getSource());
                    if (controller == null) return 0;
                    feedback(context.getSource(), Component.literal(controller.resume()));
                    return 1;
                }))
            .then(literal("stop")
                .executes(context -> {
                    CameraController controller = getCameraControllerForCommand(context.getSource());
                    if (controller == null) return 0;
                    feedback(context.getSource(), Component.literal(controller.stop()));
                    return 1;
                }))
            .then(literal("status")
                .executes(context -> cameraStatus(context.getSource())))
            .then(literal("time")
                .then(literal("day")
                    .executes(context -> setCameraTime(context.getSource(), 1000)))
                .then(literal("noon")
                    .executes(context -> setCameraTime(context.getSource(), 6000)))
                .then(literal("sunset")
                    .executes(context -> setCameraTime(context.getSource(), 12000)))
                .then(literal("night")
                    .executes(context -> setCameraTime(context.getSource(), 13000)))
                .then(literal("midnight")
                    .executes(context -> setCameraTime(context.getSource(), 18000)))
                .then(argument("ticks",
                        LongArgumentType.longArg(0, 23999))
                    .executes(context -> {
                        long ticks = LongArgumentType.getLong(context, "ticks");
                        return setCameraTime(context.getSource(), ticks);
                    })));
    }

    /**
     * 标记时记录相机姿态及对应的场景状态，供工具之后自动拍摄文档截图。
     */
    LiteralArgumentBuilder<
            S> shotCommand() {
        return literal("shot")
            .executes(context -> listShots(context.getSource()))
            .then(literal("mark")
                .then(argument("name",
                        StringArgumentType.word())
                    .executes(context -> markShot(
                            context.getSource(),
                            StringArgumentType.getString(context, "name")))))
            .then(literal("list")
                .executes(context -> listShots(context.getSource())))
            .then(literal("remove")
                .then(argument("name",
                        StringArgumentType.word())
                    .executes(context -> {
                        CameraController controller = getCameraControllerForCommand(context.getSource());
                        if (controller == null) return 0;
                        feedback(context.getSource(), Component.literal(controller.removeStillShot(
                                DOCS_SHOT_SET, StringArgumentType.getString(context, "name"))));
                        return 1;
                    })));
    }

    private int markShot(S source, String name) {
        CameraController controller = getCameraControllerForCommand(source);
        if (controller == null) return 0;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) {
            feedback(source, Component.literal("尚未加载世界。"));
            return 0;
        }
        CameraController.StillShotScene scene = new CameraController.StillShotScene(
                StillShot.Weather.of(client.level.isRaining(), client.level.isThundering()),
                MinecraftRuntime.isRtxEnabled(),
                renderer().getCloudRenderer() != null && renderer().getCloudRenderer().isProceduralClouds());
        feedback(source, Component.literal(controller.markStillShot(DOCS_SHOT_SET, name, scene)));
        return 1;
    }

    private int listShots(S source) {
        CameraController controller = getCameraControllerForCommand(source);
        if (controller == null) return 0;
        for (String line : controller.describeStillShots(DOCS_SHOT_SET).split("\n")) {
            feedback(source, Component.literal(line));
        }
        return 1;
    }

    private int cameraStatus(
            S source) {
        CameraController controller = getCameraControllerForCommand(source);
        if (controller == null) return 0;
        feedback(source, Component.literal(controller.status()));
        return 1;
    }

    private int playCamera(
            S source,
            String name,
            CameraPlaybackMode mode) {
        CameraController controller = getCameraControllerForCommand(source);
        if (controller == null) return 0;
        feedback(source, Component.literal(controller.play(name, mode)));
        return 1;
    }

    private int setCameraTime(
            S source,
            long timeOfDay) {
        CameraController controller = getCameraControllerForCommand(source);
        if (controller == null) return 0;
        feedback(source, Component.literal(controller.setTimeOfDay(timeOfDay)));
        return 1;
    }

    private CameraController getCameraControllerForCommand(
            S source) {
        if (renderer() == null || !renderer().isInitialized() || renderer().getCameraController() == null) {
            feedback(source, Component.literal("RTX Remix 渲染器尚未初始化，无法使用相机控制器。"));
            return null;
        }
        if (renderer().getBenchmarkController() != null && renderer().getBenchmarkController().isRunning()) {
            feedback(source, Component.literal("基准测试期间无法使用相机控制。"));
            return null;
        }
        return renderer().getCameraController();
    }

    private BlockTextureManager getTextureManager() {
        if (renderer() == null || !renderer().isInitialized()) {
            return null;
        }
        return renderer().getTextureManager();
    }

    private void sendWaterStatus(S source,
                                 BlockTextureManager textureManager) {
        feedback(source, Component.literal("水面材质"));
        feedback(source, Component.literal("  折射率：" + textureManager.getWaterIor()));
        feedback(source, Component.literal("  透射颜色："
                + textureManager.getWaterTransmittanceR() + ", "
                + textureManager.getWaterTransmittanceG() + ", "
                + textureManager.getWaterTransmittanceB()));
        feedback(source, Component.literal(
                "  透射距离：" + textureManager.getWaterTransmittanceDistance()));
    }

    private void sendCutoutSssStatus(
            S source,
            BlockTextureManager textureManager) {
        feedback(source, Component.literal("镂空次表面散射材质"));
        feedback(source, Component.literal(
                "  图集材质：" + switchState(textureManager.hasCutoutSssAtlasMaterial())));
        feedback(source, Component.literal(
                "  透射距离：" + textureManager.getCutoutSssTransmissionDistance()));
        feedback(source, Component.literal("  各向异性：" + textureManager.getCutoutSssAnisotropy()));
        feedback(source, Component.literal("  备用反照率："
                + textureManager.getCutoutSssAlbedoR() + ", "
                + textureManager.getCutoutSssAlbedoG() + ", "
                + textureManager.getCutoutSssAlbedoB()));
        feedback(source, Component.literal(
                "  反照率贴图：" + switchState(textureManager.isCutoutSssAlbedoTextureEnabled())));
    }
}
