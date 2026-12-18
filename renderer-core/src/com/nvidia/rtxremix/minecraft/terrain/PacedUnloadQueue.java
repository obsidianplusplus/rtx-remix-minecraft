/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * 缓存集成服务器尚未发给本地客户端的区块卸载请求，每刻仅发送一部分，避免一次卸载后方整行区块。
 *
 * <p>按入队顺序保存区块位置键（{@code ChunkPos.toLong}），每个键最多出现一次。为保证正确性，必须满足下列条件。
 * <ul>
 *   <li>与持有队列的发送器相同，只能由集成服务器线程访问。</li>
 *   <li>同一键不能既在发送器中等待发送，又在此等待卸载。若该列还在等待发送，发送器直接移除待发项。
 *       重新加入列时，须先{@link #cancelForResend 取消}其已排队的卸载，再放回待发集合。这样重发区块数据后就不会再收到旧卸载请求。</li>
 *   <li>取消卸载后，客户端仍持有该列，发送器则将其视为待发。须记住客户端持有的副本，直到数据{@link #markSent 写出}，
 *       或发送器未发包就{@link #dropPending 丢弃待发列}。后一种情况需要再次卸载，因此重新入队。
 *       原版会立刻写出卸载包，待发列一定是客户端未收到的列，所以无需记录这一状态。</li>
 *   <li>队列中的列一旦到达客户端区块环形缓存的最外圈，就必须在当刻发送卸载，无论预算如何。
 *       再跨越一次边界后客户端就会忽略卸载，在槽位被复用前一直保留过期的列。</li>
 * </ul>
 */
public final class PacedUnloadQueue {

    private final LongLinkedOpenHashSet keys = new LongLinkedOpenHashSet();
    private final LongOpenHashSet heldWhilePending = new LongOpenHashSet();

    /** 将 {@code key} 对应的卸载请求入队，已入队时保持原位置。 */
    public void enqueue(long key) {
        keys.add(key);
    }

    /**
     * 发送器正将 {@code key} 重新加入待发集合。取消对应的排队卸载，因为接下来的数据会原地重载客户端副本。
     * 在数据发出或列被丢弃前，继续记录客户端仍持有该副本。
     * @return 是否取消了已排队的卸载
     */
    public boolean cancelForResend(long key) {
        if (!keys.remove(key)) {
            return false;
        }
        heldWhilePending.add(key);
        return true;
    }

    /** {@code key} 的数据已写出，客户端副本已经更新。 */
    public void markSent(long key) {
        heldWhilePending.remove(key);
    }

    /**
     * 发送器即将卸载 {@code key} 或不发包直接将其从待发集合移除。清除已持有副本的记录。若此前有副本且 {@code unloadOwed} 为真，
     * 即满足原版写出卸载的条件（列待处理且玩家存活），重新排入卸载请求。
     * @return 是否重新排入了卸载请求
     */
    public boolean dropPending(long key, boolean unloadOwed) {
        if (!heldWhilePending.remove(key)) {
            return false;
        }
        if (unloadOwed) {
            enqueue(key);
        }
        return unloadOwed;
    }

    public int size() {
        return keys.size();
    }

    /** 清空所有排队卸载请求和已持有副本记录。 */
    public void clear() {
        keys.clear();
        heldWhilePending.clear();
    }

    /** 按先入先出顺序发送队列中的所有键，并返回发送数量。 */
    public int drainAll(LongConsumer send) {
        int sent = 0;
        while (!keys.isEmpty()) {
            send.accept(keys.removeFirstLong());
            sent++;
        }
        return sent;
    }

    /**
     * 先按入队顺序发送 {@code lastChance} 判定为必须立即处理的全部键，再从剩余队列中按先后发送，直至总数达到 {@code budget}。
     * 必须立即处理的键会计入预算，但不受预算拦截。
     * @return 实际发送的键数量
     */
    public int drain(int budget, LongPredicate lastChance, LongConsumer send) {
        int sent = 0;
        LongIterator it = keys.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            if (lastChance.test(key)) {
                it.remove();
                send.accept(key);
                sent++;
            }
        }
        while (sent < budget && !keys.isEmpty()) {
            send.accept(keys.removeFirstLong());
            sent++;
        }
        return sent;
    }
}
