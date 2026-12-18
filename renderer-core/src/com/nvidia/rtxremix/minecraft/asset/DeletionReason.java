/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

/** 每次销毁原生资源必须标明原因，以便从异常与日志中追踪生命周期。 */
public enum DeletionReason {
    NOT_DELETED,
    DIRECT_REQUEST
}
