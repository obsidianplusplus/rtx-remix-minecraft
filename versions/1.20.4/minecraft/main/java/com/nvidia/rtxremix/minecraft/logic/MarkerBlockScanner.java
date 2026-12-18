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
import net.minecraft.world.level.chunk.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.function.BooleanSupplier;

/** 从命令方块的标记中读取区域。重复扫描时清理已经消失的标记。 */
public final class MarkerBlockScanner {
    private static final Logger LOGGER = LoggerFactory.getLogger(MarkerBlockScanner.class);
    private static final String MARKER = "rtx zone define";

    private MarkerBlockScanner() {
    }

    public static void rescan(MinecraftServer server, ZoneRegistry registry) {
        rescan(server, registry, () -> true);
    }

    public static void rescan(MinecraftServer server, ZoneRegistry registry, BooleanSupplier sessionIsCurrent) {
        server.execute(() -> {
            if (!sessionIsCurrent.getAsBoolean()) {
                return;
            }
            int scanned = 0;
            int viewDistance = server.getPlayerList().getViewDistance();
            for (ServerLevel world : server.getAllLevels()) {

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

                    LOGGER.info("Zone '{}' -> channel '{}' registered from command block at {}",
                            zone.name(), zone.channel(), pos.toShortString());
                } else {
                    LOGGER.debug("Zone '{}' -> channel '{}' re-registered from command block at {}",
                            zone.name(), zone.channel(), pos.toShortString());
                }
            } catch (RuntimeException e) {

                LOGGER.warn("Ignoring malformed rtx zone command block at {}: {}", pos.toShortString(), e.getMessage());
            }
        }
    }
}
