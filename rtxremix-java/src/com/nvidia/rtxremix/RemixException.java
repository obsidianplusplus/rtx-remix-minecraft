/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * Remix API 调用失败时抛出的异常。
 */
public class RemixException extends RuntimeException {
    private final int errorCode;

    public RemixException(String message, int errorCode) {
        super(message + ": " + ErrorCode.toString(errorCode));
        this.errorCode = errorCode;
    }

    public RemixException(String message) {
        super(message);
        this.errorCode = ErrorCode.GENERAL_FAILURE;
    }

    /**
     * 返回 Remix API 错误码。
     */
    public int getErrorCode() {
        return errorCode;
    }
}
