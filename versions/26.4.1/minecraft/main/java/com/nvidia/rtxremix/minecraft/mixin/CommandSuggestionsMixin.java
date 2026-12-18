/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.SuggestionBox;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** 只为聊天框补全本地命令，保持连接上的命令校验、签名和加载器命令树不变。 */
@Mixin(CommandSuggestions.class)
abstract class CommandSuggestionsMixin {
    @Shadow @Final private Screen screen;
    @Shadow @Final private EditBox input;
    @Unique private SuggestionBox rtxremix$local;

    @Unique
    <S> CommandDispatcher<S> rtxremix$createCommands() {
        var dispatcher = new CommandDispatcher<S>();
        // 转成补全树时原版仅保留节点是否完整，实际执行由 ChatInputMixin 在本地处理。
        Command<S> complete = context -> Command.SINGLE_SUCCESS;
        var root = LiteralArgumentBuilder.<S>literal("rtx").executes(complete);
        for (String name : List.of("status", "on", "off", "settings")) {
            root.then(LiteralArgumentBuilder.<S>literal(name).executes(complete));
        }
        dispatcher.register(root);
        return dispatcher;
    }

    @ModifyExpressionValue(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;commandSuggestions()Lnet/minecraft/commands/SuggestionBox;"))
    private SuggestionBox rtxremix$chatCommands(SuggestionBox original) {
        if (!(screen instanceof ChatScreen) || !rtxremix$isLocal(input.getValue())) return original;
        if (rtxremix$local == null) rtxremix$local = SuggestionBox.fromFullTree(rtxremix$createCommands());
        return rtxremix$local;
    }

    @Unique
    boolean rtxremix$isLocal(String text) {
        return text.equals("/rtx") || text.startsWith("/rtx ");
    }

    @ModifyExpressionValue(method = "updateCommandInfo", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/commands/SuggestionBox$Result;computeSuggestions(I)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Suggestions> rtxremix$chatRoots(CompletableFuture<Suggestions> original) {
        if (!(screen instanceof ChatScreen)) return original;
        return rtxremix$addRoot(original, input.getValue(), input.getCursorPosition());
    }

    @Unique
    CompletableFuture<Suggestions> rtxremix$addRoot(CompletableFuture<Suggestions> original,
                                                    String text, int cursor) {
        // 根命令尚未输完时保留服务器和加载器给出的全部候选项及提示文字。
        if (cursor != text.length() || cursor < 1 || cursor >= 4 || !"/rtx".startsWith(text)) return original;
        return original.thenApply(existing -> {
            for (var suggestion : existing.getList()) {
                if ("rtx".equals(suggestion.getText())) return existing;
            }
            var local = new SuggestionsBuilder(text, 1).suggest("rtx").build();
            return Suggestions.merge(text, List.of(existing, local));
        });
    }
}
