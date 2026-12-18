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

/** 仅对本地连接限制区块收发。即将离开客户端环形缓存的卸载请求必须立刻送达。 */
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

    @Inject(method = "dropChunk", at = @At("HEAD"))
    private void rtxremix$rearmHeldCopy(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        if (player.isRemoved()) {
            rtxremix$unloads.clear();
            return;
        }
        long key = pos.toLong();
        rtxremix$unloads.dropPending(key, pendingChunks.contains(key) && player.isAlive());
    }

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

    @Inject(method = "markChunkPendingToSend", at = @At("HEAD"))
    private void rtxremix$cancelQueuedUnload(LevelChunk chunk, CallbackInfo ci) {
        rtxremix$unloads.cancelForResend(chunk.getPos().toLong());
    }

    @WrapOperation(
            method = "sendNextChunks",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/network/PlayerChunkSender;sendChunk(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;)V"))
    private void rtxremix$markSent(ServerGamePacketListenerImpl handler, ServerLevel world, LevelChunk chunk,
                                   Operation<Void> original) {
        rtxremix$unloads.markSent(chunk.getPos().toLong());
        original.call(handler, world, chunk);
    }

    @Inject(method = "sendNextChunks", at = @At("HEAD"))
    // 在原版检查发送额度前处理卸载，防止被未确认的区块批次阻塞。
    private void rtxremix$drainQueuedUnloads(ServerPlayer player, CallbackInfo ci) {
        if (!memoryConnection) {
            return;
        }
        if (rtxremix$unloads.size() == 0) {

            LocalChunkBatchPacing.recordUnloadBatch(0, 0);
            return;
        }
        ServerGamePacketListenerImpl handler = player.connection;
        LongConsumer send = key -> handler.send(new ClientboundForgetLevelChunkPacket(new ChunkPos(key)));
        if (!MinecraftRuntime.isRtxEnabled()) {

            LocalChunkBatchPacing.recordUnloadBatch(rtxremix$unloads.drainAll(send), 0);
            return;
        }
        ChunkPos centre = player.chunkPosition();
        int ringRadius = LocalChunkBatchPacing.clientRingRadius(player.server.getPlayerList().getViewDistance());
        int sent = rtxremix$unloads.drain(
                LocalChunkBatchPacing.unloadBatchSize(rtxremix$unloads.size()),
                key -> Math.max(Math.abs(centre.x - ChunkPos.getX(key)), Math.abs(centre.z - ChunkPos.getZ(key))) >= ringRadius,
                send);
        LocalChunkBatchPacing.recordUnloadBatch(sent, rtxremix$unloads.size());
    }
}
