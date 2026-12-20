package com.nowcent.mc.component.task

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.commands.arguments.EntityArgument
import net.minecraft.commands.arguments.selector.EntitySelectorParser
import java.util.UUID
import java.util.concurrent.CompletableFuture

internal object TaskTargets {
    private const val SELECTORS = "aenprs"
    private val players = EntityArgument.players()

    fun resolve(input: String, source: CommandSourceStack, board: TaskBoard): Set<UUID> {
        val reader = StringReader(input)
        val targets = linkedSetOf<UUID>()
        reader.skipWhitespace()
        while (reader.canRead()) {
            val start = reader.cursor
            if (startsSelector(reader)) {
                val selected = players.parse(reader, source).findPlayers(source)
                if (selected.isEmpty()) {
                    throw TaskBoardException("选择器 ${input.substring(start, reader.cursor)} 没有匹配到在线玩家。")
                }
                if (reader.canRead() && !reader.peek().isWhitespace()) {
                    throw TaskBoardException("请用空格分隔多个分配对象。")
                }
                selected.mapTo(targets) { it.uuid }
            } else {
                val name = readName(reader)
                targets.add(resolveName(name, source, board))
            }
            reader.skipWhitespace()
        }
        if (targets.isEmpty()) throw TaskBoardException("请指定至少一位玩家。")
        return targets
    }

    fun resolveName(input: String, source: CommandSourceStack, board: TaskBoard): UUID {
        val name = input.removePrefix("@")
        val online = source.server.playerList.getPlayerByName(name)
        return online?.uuid ?: board.playerId(name)
            ?: throw TaskBoardException("找不到玩家 $input。请确认名字，或让该玩家先上线一次。")
    }

    fun suggest(
        source: CommandSourceStack,
        builder: SuggestionsBuilder,
        allowSelectors: Boolean
    ): CompletableFuture<Suggestions> {
        val reader = StringReader(builder.input).apply { cursor = builder.start }
        var start = reader.cursor
        var selector: EntitySelectorParser? = null
        while (reader.canRead()) {
            start = reader.cursor
            selector = null
            if (allowSelectors && startsSelector(reader)) {
                selector = EntitySelectorParser(reader, EntitySelectorParser.allowSelectors(source))
                try {
                    selector.parse()
                } catch (_: CommandSyntaxException) {
                    break
                }
            } else {
                readName(reader)
            }
            if (!reader.canRead() || !reader.peek().isWhitespace() || !allowSelectors) break
            reader.skipWhitespace()
            start = reader.cursor
            selector = null
        }

        val nameBuilder = builder.createOffset(start)
        val names = TaskBoard.get(source.server).knownPlayerNames()
        val prefixedNames = names.map { "@$it" }
        val nameSuggestions = SharedSuggestionProvider.suggest(names + prefixedNames, nameBuilder)
        val partial = nameBuilder.remaining
        if (!allowSelectors || (selector == null && partial.isNotEmpty() && partial != "@")) return nameSuggestions
        if (selector == null) {
            reader.cursor = start
            selector = EntitySelectorParser(reader, EntitySelectorParser.allowSelectors(source))
            try {
                selector.parse()
            } catch (_: CommandSyntaxException) {
                // The parser also provides completions for an unfinished selector.
            }
        }
        return selector.fillSuggestions(builder) {}.thenCombine(nameSuggestions) { vanilla, named ->
            Suggestions.merge(builder.input, listOf(vanilla, named))
        }
    }

    private fun startsSelector(reader: StringReader): Boolean =
        reader.canRead(2) && reader.peek() == '@' && reader.peek(1) in SELECTORS &&
            (!reader.canRead(3) || reader.peek(2) == '[' || reader.peek(2).isWhitespace())

    private fun readName(reader: StringReader): String {
        val start = reader.cursor
        while (reader.canRead() && !reader.peek().isWhitespace()) reader.skip()
        return reader.string.substring(start, reader.cursor)
    }
}
