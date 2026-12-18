/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace water_normals {

struct Stats {
    double generationSeconds;
};

// 标准 12×10 RG8_UNORM 序列帧贴图的大小。
std::size_t textureSize();

// 生成标准 120 帧 RG8_UNORM 序列帧贴图，按 12×10 排列，每帧边长为 1024 像素，
// 直接写入调用方提供的内存。
// 此函数独立于 Remix 运行时，不会加载 d3d9.dll。
int generate(
    std::uint8_t* output,
    std::size_t outputSize,
    std::uint64_t seed,
    Stats* stats,
    std::string* error);

} // 命名空间 water_normals 结束。
