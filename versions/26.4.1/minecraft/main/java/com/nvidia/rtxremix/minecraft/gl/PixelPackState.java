/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import static org.lwjgl.opengl.GL21C.*;

/**
 * RenderPearl 读回窗口后会保留窗口宽度作为 GL_PACK_ROW_LENGTH。
 * 天空的 PBO 和实体的内存只为自身像素分配空间，读回时必须暂时改成紧密排列。
 * 每个使用者持有一份状态，仅供渲染线程使用。
 */
public final class PixelPackState implements AutoCloseable {
    interface Driver {
        int get(int key);
        void store(int key, int value);
        void bind(int buffer);
    }

    private static final Driver OPEN_GL = new Driver() {
        public int get(int key) { return glGetInteger(key); }
        public void store(int key, int value) { glPixelStorei(key, value); }
        public void bind(int buffer) { glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer); }
    };

    private final Driver driver;
    private int previousBuffer;
    private int rowLength;
    private int alignment;
    private int skipRows;
    private int skipPixels;
    private int swapBytes;
    private boolean active;

    public PixelPackState() {
        this(OPEN_GL);
    }

    PixelPackState(Driver driver) {
        this.driver = driver;
    }

    /** 缓冲名为零时写入 CPU 地址，否则指针参数是 PBO 内的字节偏移。 */
    public PixelPackState begin(int buffer) {
        if (active) throw new IllegalStateException("像素读回尚未结束");
        previousBuffer = driver.get(GL_PIXEL_PACK_BUFFER_BINDING);
        rowLength = driver.get(GL_PACK_ROW_LENGTH);
        alignment = driver.get(GL_PACK_ALIGNMENT);
        skipRows = driver.get(GL_PACK_SKIP_ROWS);
        skipPixels = driver.get(GL_PACK_SKIP_PIXELS);
        swapBytes = driver.get(GL_PACK_SWAP_BYTES);
        active = true;
        driver.bind(buffer);
        driver.store(GL_PACK_ROW_LENGTH, 0);
        driver.store(GL_PACK_ALIGNMENT, 1);
        driver.store(GL_PACK_SKIP_ROWS, 0);
        driver.store(GL_PACK_SKIP_PIXELS, 0);
        driver.store(GL_PACK_SWAP_BYTES, GL_FALSE);
        return this;
    }

    @Override
    public void close() {
        if (!active) return;
        driver.store(GL_PACK_SWAP_BYTES, swapBytes);
        driver.store(GL_PACK_SKIP_PIXELS, skipPixels);
        driver.store(GL_PACK_SKIP_ROWS, skipRows);
        driver.store(GL_PACK_ALIGNMENT, alignment);
        driver.store(GL_PACK_ROW_LENGTH, rowLength);
        driver.bind(previousBuffer);
        active = false;
    }
}
