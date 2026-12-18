/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.visibility;

import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.renderer.SectionOcclusionGraph.Node;

/** 使用平铺数组保存一次可见性遍历抵达的区段集合。 */
public final class ReachedChunkSet extends LinkedHashSet<Node> {
    private Node[] order;
    private int count;
    private int[] stamp;
    private long[] originAtIndex;
    private int walk = 1;

    public ReachedChunkSet(int chunkCount) {
        super(0);
        order = new Node[Math.max(64, chunkCount / 8)];
        stamp = new int[Math.max(1, chunkCount)];
        originAtIndex = new long[Math.max(1, chunkCount)];
    }

    /** 清空当前集合，数组留给下一轮遍历复用。 */
    @Override
    public void clear() {
        Arrays.fill(order, 0, count, null);
        count = 0;
        if (++walk == 0) {
            Arrays.fill(stamp, 0);
            walk = 1;
        }
    }

    @Override
    public boolean add(Node info) {
        int index = info.section.index;
        if (index < 0 || index >= stamp.length) {
            throw new IllegalArgumentException("Section index " + index + " outside storage of " + stamp.length);
        }
        long origin = info.section.getOrigin().asLong();
        if (stamp[index] == walk && originAtIndex[index] == origin) {
            return false;
        }
        stamp[index] = walk;
        originAtIndex[index] = origin;
        if (count == order.length) {
            order = Arrays.copyOf(order, order.length * 2);
        }
        order[count++] = info;
        return true;
    }

    @Override
    public boolean contains(Object o) {
        if (!(o instanceof Node info)) {
            return false;
        }
        int index = info.section.index;
        return index >= 0 && index < stamp.length && stamp[index] == walk
                && originAtIndex[index] == info.section.getOrigin().asLong();
    }

    @Override
    public int size() {
        return count;
    }

    @Override
    public boolean isEmpty() {
        return count == 0;
    }

    @Override
    public Iterator<Node> iterator() {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                return next < count;
            }

            @Override
            public Node next() {
                if (next >= count) {
                    throw new NoSuchElementException();
                }
                return order[next++];
            }
        };
    }

    @Override
    public void forEach(Consumer<? super Node> action) {
        for (int i = 0; i < count; i++) {
            action.accept(order[i]);
        }
    }

    @Override
    public Spliterator<Node> spliterator() {
        return Spliterators.spliterator(order, 0, count, Spliterator.ORDERED | Spliterator.DISTINCT);
    }

    @Override
    public Object[] toArray() {
        return Arrays.copyOf(order, count, Object[].class);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T[] toArray(T[] a) {
        if (a.length < count) {
            return (T[]) Arrays.copyOf(order, count, a.getClass());
        }
        System.arraycopy(order, 0, a, 0, count);
        if (a.length > count) {
            a[count] = null;
        }
        return a;
    }

    @Override
    public Node getFirst() {
        if (count == 0) {
            throw new NoSuchElementException();
        }
        return order[0];
    }

    @Override
    public Node getLast() {
        if (count == 0) {
            throw new NoSuchElementException();
        }
        return order[count - 1];
    }

    @Override
    public boolean remove(Object o) {
        throw unsupported();
    }

    @Override
    public boolean removeIf(Predicate<? super Node> filter) {
        throw unsupported();
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        throw unsupported();
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        throw unsupported();
    }

    @Override
    public void addFirst(Node info) {
        throw unsupported();
    }

    @Override
    public void addLast(Node info) {
        throw unsupported();
    }

    @Override
    public Node removeFirst() {
        throw unsupported();
    }

    @Override
    public Node removeLast() {
        throw unsupported();
    }

    @Override
    public LinkedHashSet<Node> reversed() {
        throw unsupported();
    }

    @Override
    public Object clone() {
        throw unsupported();
    }

    private static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException("reached-section set supports add, contains, size and iteration only");
    }
}
