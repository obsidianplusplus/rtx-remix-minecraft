/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class CommandSuggestionsMixinTest {
    private final CommandSuggestionsMixin chat = new CommandSuggestionsMixin() {};
    private final CommandDispatcher<Object> commands = chat.rtxremix$createCommands();

    private ParseResults<Object> parse(String text) {
        assertTrue(chat.rtxremix$isLocal(text));
        var reader = new StringReader(text);
        reader.skip();
        return commands.parse(reader, new Object());
    }

    @Test
    void validLocalCommandsParseCompletelyWithoutOperatorPermissions() {
        for (String text : List.of("/rtx", "/rtx status", "/rtx on", "/rtx off", "/rtx settings")) {
            var parsed = parse(text);
            assertFalse(parsed.getReader().canRead(), text);
            assertTrue(parsed.getExceptions().isEmpty(), text);
            assertNotNull(parsed.getContext().getCommand(), text);
        }
        assertTrue(parse("/rtx invalid").getReader().canRead());
    }

    @Test
    void completesSubcommandsAtTheCorrectChatOffset() {
        var all = commands.getCompletionSuggestions(parse("/rtx "), 5).join();
        assertEquals(List.of("off", "on", "settings", "status"), names(all));
        var options = commands.getCompletionSuggestions(parse("/rtx s"), 6).join();
        assertEquals(List.of("settings", "status"), names(options));
        assertEquals("/rtx settings", options.getList().getFirst().apply("/rtx s"));
    }

    @Test
    void mergesPartialRootWithOtherCompletionsAndLeavesOtherCommandsAlone() {
        var waiting = new CompletableFuture<Suggestions>();
        var merged = chat.rtxremix$addRoot(waiting, "/rt", 3);
        assertFalse(merged.isDone());
        waiting.complete(new SuggestionsBuilder("/rt", 1).suggest("rtxserver").build());
        assertEquals(List.of("rtx", "rtxserver"), names(merged.join()));
        var existing = new SuggestionsBuilder("/r", 1).suggest("rtx", () -> "服务器命令").build();
        assertSame(existing, chat.rtxremix$addRoot(CompletableFuture.completedFuture(existing), "/r", 2).join());
        assertSame(waiting, chat.rtxremix$addRoot(waiting, "/rt", 1));
        for (String text : List.of("/rtxserver", "/say /rtx on", "rtx on", "/rts")) {
            assertFalse(chat.rtxremix$isLocal(text));
            assertSame(waiting, chat.rtxremix$addRoot(waiting, text, text.length()));
        }
    }

    private static List<String> names(Suggestions suggestions) {
        return suggestions.getList().stream().map(Suggestion::getText).toList();
    }
}
