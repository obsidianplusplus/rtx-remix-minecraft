/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按内容摘要记录每个发行版附带的作者可编辑文件，识别未被修改的旧版默认配置。历史记录只追加，不删除。 */
public final class ShippedPayloadHistory {

    /** 随模组打包的已发布文件摘要清单，与资源同步维护。 */
    public static final String RESOURCE = "/rtx-remix-shipped-payload.sha256";

    private static final String SEPARATOR = "  ";
    private static final int HASH_LENGTH = 64;

    private final Map<String, Set<String>> hashesByPath;

    private ShippedPayloadHistory(Map<String, Set<String>> hashesByPath) {
        this.hashesByPath = hashesByPath;
    }

    /** 读取包内清单，缺失或格式错误时抛出输入输出异常。 */
    public static ShippedPayloadHistory loadBundled() throws IOException {
        try (InputStream in = ShippedPayloadHistory.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IOException("Missing shipped payload history " + RESOURCE);
            }
            List<String> lines = new ArrayList<>();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
            return parse(lines);
        }
    }

    /** 逐行解析 SHA-256 摘要和文件路径，忽略空行与井号注释。 */
    public static ShippedPayloadHistory parse(List<String> lines) throws IOException {
        Map<String, Set<String>> hashesByPath = new HashMap<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int separator = trimmed.indexOf(SEPARATOR);
            String hash = separator < 0 ? "" : trimmed.substring(0, separator);
            String path = separator < 0 ? "" : trimmed.substring(separator + SEPARATOR.length());
            if (hash.length() != HASH_LENGTH || !hash.chars().allMatch(ShippedPayloadHistory::isLowerHex)
                    || path.isEmpty()) {
                throw new IOException("Malformed shipped payload history line: " + line);
            }
            hashesByPath.computeIfAbsent(path, p -> new HashSet<>()).add(hash);
        }
        return new ShippedPayloadHistory(hashesByPath);
    }

    /** 以包内 native 目录下的相对路径和内容摘要判断是否曾经分发此文件，路径分隔符统一为正斜线。 */
    public boolean shipped(String path, String contentHash) {
        Set<String> hashes = hashesByPath.get(path);
        return hashes != null && hashes.contains(contentHash);
    }

    /** 先把 CRLF 换行归一化为 LF，再计算文件 SHA-256 并返回小写十六进制字符串。 */
    public static String contentHash(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        byte[] folded = new byte[content.length];
        int length = 0;
        for (int i = 0; i < content.length; i++) {
            if (content[i] == '\r' && i + 1 < content.length && content[i + 1] == '\n') {
                continue;
            }
            folded[length++] = content[i];
        }
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform provides SHA-256", e);
        }
        sha256.update(folded, 0, length);
        byte[] digest = sha256.digest();
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(Character.forDigit((value >>> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString();
    }

    private static boolean isLowerHex(int c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
    }
}
