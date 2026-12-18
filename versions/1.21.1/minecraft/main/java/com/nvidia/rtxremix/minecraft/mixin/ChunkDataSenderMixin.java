/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.PacedUnloadQueue;
import com.nvidia.rtxremix.minecraft.terrain.LocalChunkBatchPacing;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.LongConsumer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** 对本地集成服务端的区块交付进行节流，优先让靠近玩家的区块到达。 */
@Mixin(PlayerChunkSender.class)
public abstract class ChunkDataSenderMixin {
    @Shadow
    @Final
    private LongSet pendingChunks;

    @Shadow
    @Final
    private boolean memoryConnection;

    @Shadow
    private float batchQuota;

    private final PacedUnloadQueue rtxremix$unloads = new PacedUnloadQueue();

    @Inject(method = "collectChunksToSend", at = @At("HEAD"), cancellable = true)
    private void rtxremix$paceLocalBatch(ChunkMap chunkLoadingManager, ChunkPos playerPos,
                                         CallbackInfoReturnable<List<LevelChunk>> cir) {
        if (!memoryConnection || !LocalChunkBatchPacing.ENABLED || !MinecraftRuntime.isRtxEnabled()) {
            return;
        }
        int batch = LocalChunkBatchPacing.batchSize(pendingChunks.size());
        List<LevelChunk> selected = LocalChunkBatchPacing.takeNearest(pendingChunks, batch,
                chunkLoadingManager::getChunkToSend,
                chunk -> chunk.getPos().toLong(),
                chunk -> playerPos.distanceSquared(chunk.getPos()));
        batchQuota = selected.size() + 1.0f;
        LocalChunkBatchPacing.recordBatch(selected.size(), pendingChunks.size());
        cir.setReturnValue(selected);
    }

    /** 先判断该列是否还在待发送集合中；尚未送达客户端的区块无需发送卸载包。 */
    @Inject(method = "dropChunk", at = @At("HEAD"))
    private void rtxremix$rearmHeldCopy(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        if (player.isRemoved()) {
            rtxremix$unloads.clear();
            return;
        }
        long key = pos.toLong();
        rtxremix$unloads.dropPending(key, pendingChunks.contains(key) && player.isAlive());
    }

    /** 仅将卸载数据包放入待发送队列，保留原版对服务端跟踪状态的维护。 */
    @WrapOperation(
            method = "dropChunk",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private void rtxremix$queueLocalUnload(ServerGamePacketListenerImpl handler, Packet<?> packet, Operation<Void> original,
                                           ServerPlayer player, ChunkPos pos) {
        if (!memoryConnection || !LocalChunkBatchPacing.UNLOAD_ENABLED || !MinecraftRuntime.isRtxEnabled()) {
            original.call(handler, packet);
            return;
        }
        rtxremix$unloads.enqueue(pos.toLong());
    }

    // 不受当前 RTX 开关限制，切换前可能仍有积压项。
    @Inject(method = "markChunkPendingToSend", at = @At("HEAD"))
    private void rtxremix$cancelQueuedUnload(LevelChunk chunk, CallbackInfo ci) {
        rtxremix$unloads.cancelForResend(chunk.getPos().toLong());
    }

    /** 任何区块数据重新发送都会使该列之前排队的卸载失效，包括原版发送路径。 */
    @WrapOperation(
            method = "sendNextChunks",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/network/PlayerChunkSender;sendChunk(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;)V"))
    private void rtxremix$markSent(ServerGamePacketListenerImpl handler, ServerLevel world, LevelChunk chunk,
                                   Operation<Void> original) {
        rtxremix$unloads.markSent(chunk.getPos().toLong());
        original.call(handler, world, chunk);
    }

    /** 在每刻区块批次开始前排出可发送的卸载，避免乱序。 */
    @Inject(method = "sendNextChunks", at = @At("HEAD"))
    private void rtxremix$drainQueuedUnloads(ServerPlayer player, CallbackInfo ci) {
        if (!memoryConnection) {
            return;
        }
        if (rtxremix$unloads.size() == 0) {
            // 队列可能被重新发送时的取消操作清空，统计值也要随之更新。
            LocalChunkBatchPacing.recordUnloadBatch(0, 0);
            return;
        }
        ServerGamePacketListenerImpl handler = player.connection;
        LongConsumer send = key -> handler.send(new ClientboundForgetLevelChunkPacket(new ChunkPos(key)));
        if (!MinecraftRuntime.isRtxEnabled()) {
            // 即使未开启地形统计也要维护累计数。
            LocalChunkBatchPacing.recordUnloadBatch(rtxremix$unloads.drainAll(send), 0);
            return;
        }
        ChunkPos centre = player.chunkPosition();
        int ringRadius = LocalChunkBatchPacing.clientRingRadius(player.server.getPlayerList().getViewDistance());
        int sent = rtxremix$unloads.drain(
                LocalChunkBatchPacing.unloadBatchSize(rtxremix$unloads.size()),
                key -> centre.getChessboardDistance(ChunkPos.getX(key), ChunkPos.getZ(key)) >= ringRadius,
                send);
        LocalChunkBatchPacing.recordUnloadBatch(sent, rtxremix$unloads.size());
    }
}
