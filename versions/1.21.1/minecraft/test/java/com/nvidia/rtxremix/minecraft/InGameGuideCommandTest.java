/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对照真实命令树验证游戏指南中的命令表。
 *
 * <p>如果指南列出未注册的命令，读者照做就会遇到未知命令错误，难以再信任文档。
 * 这里读取构建命令树的两份源码，逐条检查文档路径与树结构，避免在测试中重复注册。
 * 列出的子命令必须属于文档所写的父命令，仅在其他分支存在也不合格。
 *
 * <p>检查有意保持单向。编辑者可以选择不在指南里列出某些已注册命令。
 */
class InGameGuideCommandTest {

    private static final Path GUIDE = Path.of("docs", "IN_GAME_GUIDE.md");

    private static final List<Path> COMMAND_SOURCES = List.of(
            Path.of("versions", "1.21.1", "minecraft", "main", "java", "com",
                    "nvidia", "rtxremix", "minecraft", "RtxClientCommands.java"),
            Path.of("versions", "1.21.1", "minecraft", "main", "java", "com",
                    "nvidia", "rtxremix", "minecraft", "camera",
                    "CameraController.java"));

    /** 文档中所有命令都从这个字面量节点开始。 */
    private static final String ROOT = "rtx";

    /** {@link #registeredCommandTree()} 用这个键保存未被其他字面量节点包围的节点。 */
    private static final String NO_PARENT = "";

    /**
     * Brigadier 的字面量节点。匹配工厂调用，避免把构造聊天文本的 {@code Text.literal("...")} 当成命令节点。
     */
    private static final Pattern REGISTERED_LITERAL =
            Pattern.compile("\\bliteral\\(\"([A-Za-z0-9_-]+)\"\\)");

    /**
     * 字符串、字符和注释里的括号属于文本内容，不代表语法嵌套。
     */
    private static final Pattern STRING_OR_COMMENT = Pattern.compile(
            "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|//[^\\n]*|/\\*.*?\\*/", Pattern.DOTALL);

    /**
     * 文档中的命令路径。后续捕获组遇到第一个非纯单词标记就停止，
     * 因此 {@code <name>} 等参数占位符或表格单元格中结束代码的反引号都会截断路径。
     */
    private static final Pattern DOCUMENTED_COMMAND = Pattern.compile(
            "/rtx(?:\\s+([A-Za-z][A-Za-z0-9_-]*))?(?:\\s+([A-Za-z][A-Za-z0-9_-]*))?");

    @Test
    void everyDocumentedCommandIsRegistered() {
        Map<String, Set<String>> children = registeredCommandTree();
        List<String> documented = documentedCommandPaths();

        assertFalse(documented.isEmpty(),
                GUIDE + " has no command rows. Either the tables lost their commands or "
                        + DOCUMENTED_COMMAND.pattern() + " no longer matches how they are written.");

        List<String> missing = new ArrayList<>();
        for (String path : documented) {
            String[] literals = path.split(" ");
            if (!isFirstLevel(children, literals[0])) {
                missing.add("/rtx " + path + ": '" + literals[0] + "' is not registered under /rtx");
            } else if (literals.length > 1
                    && !children.getOrDefault(literals[0], Set.of()).contains(literals[1])) {
                missing.add("/rtx " + path + ": '" + literals[1] + "' is not registered under '"
                        + literals[0] + "'");
            }
        }

        assertTrue(missing.isEmpty(),
                GUIDE + " documents commands the tree in " + COMMAND_SOURCES + " does not build:\n"
                        + String.join("\n", new TreeSet<>(missing)));
    }

    /**
     * 任意大小的子树都可由独立方法构造，再通过 {@code .then(subtreeCommand())} 挂接。
     * 仅靠读取文本无法解析这种关系，因此没有被其他节点包围的字面量按一级命令处理。
     */
    private static boolean isFirstLevel(Map<String, Set<String>> children, String literal) {
        return children.getOrDefault(ROOT, Set.of()).contains(literal)
                || children.getOrDefault(NO_PARENT, Set.of()).contains(literal);
    }

    /**
     * 按父节点名称归类命令源码构建的字面量子节点。
     * {@link #NO_PARENT} 下放置 {@code /rtx} 自身以及独立方法构建的每棵子树的根。
     */
    private static Map<String, Set<String>> registeredCommandTree() {
        Map<String, Set<String>> children = new HashMap<>();
        for (Path source : COMMAND_SOURCES) {
            String text = read(source);
            Map<Integer, String> literals = new HashMap<>();
            Matcher matcher = REGISTERED_LITERAL.matcher(text);
            while (matcher.find()) {
                literals.put(matcher.start(), matcher.group(1));
            }
            collectNesting(blankStringsAndComments(text), literals, children);
        }
        assertFalse(children.getOrDefault(ROOT, Set.of()).isEmpty(),
                "No literal(\"...\") nodes under /rtx in " + COMMAND_SOURCES);
        return children;
    }

    /**
     * 遍历一份源码中的括号嵌套，把每个字面量挂在其构建链包围它的最内层字面量下。
     * Brigadier 用 {@code literal("parent").then(literal("child"))} 声明子项，
     * 因此子项的起始嵌套更深，并会在父项的调用链结束前闭合。
     */
    private static void collectNesting(String structure, Map<Integer, String> literals,
                                       Map<String, Set<String>> children) {
        List<String> ownerByDepth = new ArrayList<>();
        int depth = 0;
        for (int i = 0; i < structure.length(); i++) {
            String literal = literals.get(i);
            if (literal != null) {
                children.computeIfAbsent(enclosingLiteral(ownerByDepth, depth), name -> new TreeSet<>())
                        .add(literal);
                while (ownerByDepth.size() <= depth) {
                    ownerByDepth.add(null);
                }
                ownerByDepth.set(depth, literal);
                continue;
            }
            switch (structure.charAt(i)) {
                case '(' -> depth++;
                case ')' -> {
                    depth = Math.max(0, depth - 1);
                    if (ownerByDepth.size() > depth + 1) {
                        ownerByDepth.subList(depth + 1, ownerByDepth.size()).clear();
                    }
                }
                // 返回或注册调用链的语句结束时，调用链也结束。分号后的内容不属于这条链。
                case ';' -> {
                    if (depth == 0) {
                        ownerByDepth.clear();
                    }
                }
                default -> { }
            }
        }
    }

    private static String enclosingLiteral(List<String> ownerByDepth, int depth) {
        for (int d = Math.min(depth, ownerByDepth.size()) - 1; d >= 0; d--) {
            if (ownerByDepth.get(d) != null) {
                return ownerByDepth.get(d);
            }
        }
        return NO_PARENT;
    }

    /** 把字符串、字符和注释内容替换为空格后的源码。 */
    private static String blankStringsAndComments(String source) {
        StringBuilder structure = new StringBuilder(source);
        Matcher matcher = STRING_OR_COMMENT.matcher(source);
        while (matcher.find()) {
            for (int i = matcher.start(); i < matcher.end(); i++) {
                structure.setCharAt(i, ' ');
            }
        }
        return structure.toString();
    }

    /**
     * 读取指南表格中每条 {@code /rtx} 路径的第一、第二个字面量，用空格连接。
     * 表格才是命令参考，因此忽略表格外的正文。只有这样，上面的非空检查才能确保表格本身含有命令。
     */
    private static List<String> documentedCommandPaths() {
        List<String> paths = new ArrayList<>();
        for (String line : read(GUIDE).lines().toList()) {
            if (!line.stripLeading().startsWith("|")) {
                continue;
            }
            Matcher matcher = DOCUMENTED_COMMAND.matcher(line);
            while (matcher.find()) {
                StringBuilder path = new StringBuilder();
                for (int group = 1; group <= matcher.groupCount(); group++) {
                    if (matcher.group(group) == null) {
                        break;
                    }
                    if (path.length() > 0) {
                        path.append(' ');
                    }
                    path.append(matcher.group(group));
                }
                if (path.length() > 0) {
                    paths.add(path.toString());
                }
            }
        }
        return paths;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(
                    path + " is not readable. Tests run from the project root; check the working directory.", e);
        }
    }
}
