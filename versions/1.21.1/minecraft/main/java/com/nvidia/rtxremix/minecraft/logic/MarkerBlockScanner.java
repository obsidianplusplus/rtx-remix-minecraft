/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.function.BooleanSupplier;

/** 查找以命令方块定义的区域，读取区域定义命令并登记有效标记。 */
public final class MarkerBlockScanner {
    private static final Logger LOGGER = LoggerFactory.getLogger(MarkerBlockScanner.class);
    private static final String MARKER = "rtx zone define";

    private MarkerBlockScanner() {
    }

    /** 在服务端重新扫描所有玩家附近已加载的区块。 */
    public static void rescan(MinecraftServer server, ZoneRegistry registry) {
        rescan(server, registry, () -> true);
    }

    /** 切换到执行器后复查会话，避免重扫结果写入另一个世界。 */
    public static void rescan(MinecraftServer server, ZoneRegistry registry, BooleanSupplier sessionIsCurrent) {
        server.execute(() -> {
            if (!sessionIsCurrent.getAsBoolean()) {
                return;
            }
            int scanned = 0;
            int viewDistance = server.getPlayerList().getViewDistance();
            for (ServerLevel world : server.getAllLevels()) {
                // 玩家视距重叠时每个区块只扫描一次。
                HashSet<Long> visited = new HashSet<>();
                for (var player : world.players()) {
                    ChunkPos center = player.chunkPosition();
                    for (int cx = center.x - viewDistance; cx <= center.x + viewDistance; cx++) {
                        for (int cz = center.z - viewDistance; cz <= center.z + viewDistance; cz++) {
                            if (!sessionIsCurrent.getAsBoolean()) {
                                return;
                            }
                            if (!visited.add(ChunkPos.asLong(cx, cz))) {
                                continue;
                            }
                            ChunkAccess chunk = world.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
                            if (chunk instanceof LevelChunk worldChunk) {
                                scanChunk(registry, worldChunk);
                                scanned++;
                            }
                        }
                    }
                }
            }
            LOGGER.info("Zone rescan complete: {} loaded chunks scanned, {} zones registered", scanned, registry.zones().size());
        });
    }

    /** 登记所有有效的 rtx zone define 命令方块。 */
    public static void scanChunk(ZoneRegistry registry, LevelChunk chunk) {
        for (BlockEntity be : chunk.getBlockEntities().values()) {
            if (!(be instanceof CommandBlockEntity commandBlock)) {
                continue;
            }
            String command = commandBlock.getCommandBlock().getCommand();
            if (command == null) {
                continue;
            }
            String trimmed = command.strip();
            String withoutSlash = trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
            if (!withoutSlash.startsWith(MARKER)) {
                continue;
            }
            // 校验完整词边界，忽略以相同字符串开头的其他命令。
            if (withoutSlash.length() > MARKER.length()
                    && !Character.isWhitespace(withoutSlash.charAt(MARKER.length()))) {
                continue;
            }
            BlockPos pos = be.getBlockPos();
            try {
                ZoneDefinition zone = ZoneDefinition.parse(trimmed,
                        pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                ZoneDefinition previous = registry.put(zone);
                if (previous == null) {
                    // 边缘区块再次升为完整区块时会重复触发加载事件，避免重复登记标记。
                    LOGGER.info("Zone '{}' -> channel '{}' registered from command block at {}",
                            zone.name(), zone.channel(), pos.toShortString());
                } else {
                    LOGGER.debug("Zone '{}' -> channel '{}' re-registered from command block at {}",
                            zone.name(), zone.channel(), pos.toShortString());
                }
            } catch (RuntimeException e) {
                // 隔离无效方块实体，防止解析异常中断整个区块加载任务。
                LOGGER.warn("Ignoring malformed rtx zone command block at {}: {}", pos.toShortString(), e.getMessage());
            }
        }
    }
}
