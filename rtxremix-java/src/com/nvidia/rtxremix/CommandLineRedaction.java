/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 清空 Windows 命令行中的选项值，保留原始长度和各个参数的边界。
 *
 * <p>按 Microsoft C 运行库的规则解析参数。程序名在引号外的第一个空白字符处结束，后续参数以引号外的空白分隔。
 * 引号前有 2n 个反斜杠时，解析为 n 个反斜杠并切换引号状态。有 2n+1 个时，解析为 n 个反斜杠和一个字面引号。
 * 引号内连续的两个引号也表示一个字面引号。清空时保留所有引号和反斜杠的位置，确保参数划分不变。
 */
final class CommandLineRedaction {
    static final char BLANK = '*';

    /** 清空选项值后的命令行，以及实际清空的选项值数量。 */
    static final class Result {
        private final String commandLine;
        private final int blankedValues;

        Result(String commandLine, int blankedValues) {
            this.commandLine = commandLine;
            this.blankedValues = blankedValues;
        }

        String commandLine() { return commandLine; }
        int blankedValues() { return blankedValues; }
    }

    /** 单个参数去掉引号后的文本及其在原始命令行中的位置范围。 */
    private static final class Argument {
        private final String text;
        private final int start;
        private final int end;

        Argument(String text, int start, int end) {
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }

    private CommandLineRedaction() {}

    /**
     * 清空 {@code options} 中各选项的值，支持独立的下一个参数，也支持同一参数中 {@code =} 后的值。
     * @param commandLine Windows 原始命令行
     * @param options 与完整参数匹配的选项名
     * @return 清空选项值后的命令行，长度与 {@code commandLine} 相同
     */
    static Result redact(String commandLine, Collection<String> options) {
        List<Argument> arguments = split(commandLine);
        char[] chars = commandLine.toCharArray();
        int blankedValues = 0;
        for (int i = 1; i < arguments.size(); i++) {
            Argument argument = arguments.get(i);
            if (options.contains(argument.text)) {
                if (i + 1 < arguments.size()) {
                    Argument value = arguments.get(i + 1);
                    blank(chars, value.start, value.end);
                    blankedValues++;
                }
                continue;
            }
            int separator = argument.text.indexOf('=');
            if (separator > 0 && options.contains(argument.text.substring(0, separator))) {
                // 选项名不含引号，因此原始文本中的第一个等号就是分隔符。
                blank(chars, commandLine.indexOf('=', argument.start) + 1, argument.end);
                blankedValues++;
            }
        }
        return new Result(new String(chars), blankedValues);
    }

    private static void blank(char[] chars, int start, int end) {
        for (int i = start; i < end; i++) {
            if (chars[i] != '"' && chars[i] != '\\') {
                chars[i] = BLANK;
            }
        }
    }

    private static List<Argument> split(String line) {
        List<Argument> arguments = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int length = line.length();
        int pos = 0;

        boolean inQuotes = false;
        while (pos < length && (inQuotes || !isBlank(line.charAt(pos)))) {
            char c = line.charAt(pos++);
            if (c == '"') {
                inQuotes = !inQuotes;
            } else {
                text.append(c);
            }
        }
        arguments.add(new Argument(text.toString(), 0, pos));

        inQuotes = false;
        while (true) {
            while (pos < length && isBlank(line.charAt(pos))) {
                pos++;
            }
            if (pos == length) {
                return arguments;
            }
            int start = pos;
            text.setLength(0);
            while (true) {
                int backslashes = 0;
                while (pos < length && line.charAt(pos) == '\\') {
                    pos++;
                    backslashes++;
                }
                boolean literal = true;
                if (pos < length && line.charAt(pos) == '"') {
                    if (backslashes % 2 == 0) {
                        if (inQuotes && pos + 1 < length && line.charAt(pos + 1) == '"') {
                            pos++;
                        } else {
                            literal = false;
                            inQuotes = !inQuotes;
                        }
                    }
                    backslashes /= 2;
                }
                for (int i = 0; i < backslashes; i++) {
                    text.append('\\');
                }
                if (pos == length || (!inQuotes && isBlank(line.charAt(pos)))) {
                    break;
                }
                if (literal) {
                    text.append(line.charAt(pos));
                }
                pos++;
            }
            arguments.add(new Argument(text.toString(), start, pos));
        }
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t';
    }
}
