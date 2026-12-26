package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SlashCommandsTest {
    @Test
    fun ordinaryTextIsNotACommand() {
        assertNull(SlashCommands.parse(""))
        assertNull(SlashCommands.parse("   "))
        assertNull(SlashCommands.parse("привет"))
        assertNull(SlashCommands.parse("сделай /new позже"))
        assertNull(SlashCommands.parse("new"))
    }

    @Test
    fun parsesAllCommandsWithoutArguments() {
        assertEquals(SlashCommand.New, SlashCommands.parse("/new"))
        assertEquals(SlashCommand.Stop, SlashCommands.parse("/stop"))
        assertEquals(SlashCommand.Clear, SlashCommands.parse("/clear"))
        assertEquals(SlashCommand.Memory, SlashCommands.parse("/memory"))
        assertEquals(SlashCommand.Compact, SlashCommands.parse("/compact"))
        assertEquals(SlashCommand.Context, SlashCommands.parse("/context"))
        assertEquals(SlashCommand.Model(null), SlashCommands.parse("/model"))
    }

    @Test
    fun trimsWhitespaceAndIgnoresCase() {
        assertEquals(SlashCommand.New, SlashCommands.parse("  /new  "))
        assertEquals(SlashCommand.Stop, SlashCommands.parse("/STOP"))
        assertEquals(SlashCommand.Model(null), SlashCommands.parse(" /Model   "))
    }

    @Test
    fun modelWithArgumentKeepsModelId() {
        assertEquals(
            SlashCommand.Model("deepseek-v4-pro"),
            SlashCommands.parse("/model deepseek-v4-pro"),
        )
        assertEquals(
            SlashCommand.Model("deepseek-v4-pro"),
            SlashCommands.parse("/model   deepseek-v4-pro  "),
        )
        assertEquals(
            SlashCommand.Model("openai/gpt-5"),
            SlashCommands.parse("/model openai/gpt-5"),
        )
    }

    @Test
    fun russianAliasesMapToCanonicalCommands() {
        assertEquals(SlashCommand.Compact, SlashCommands.parse("/сжать"))
        assertEquals(SlashCommand.Context, SlashCommands.parse("/контекст"))
        assertEquals(SlashCommand.New, SlashCommands.parse("/новый"))
        assertEquals(SlashCommand.Stop, SlashCommands.parse("/стоп"))
        assertEquals(SlashCommand.Clear, SlashCommands.parse("/очистить"))
        assertEquals(SlashCommand.Memory, SlashCommands.parse("/память"))
        assertEquals(SlashCommand.Model("x"), SlashCommands.parse("/модель x"))
    }

    @Test
    fun unknownCommandsAreReportedWithArguments() {
        assertEquals(SlashCommand.Unknown("help", ""), SlashCommands.parse("/help"))
        assertEquals(
            SlashCommand.Unknown("foo", "bar baz"),
            SlashCommands.parse("/foo bar baz"),
        )
        assertEquals(SlashCommand.Unknown("", ""), SlashCommands.parse("/"))
        assertEquals(SlashCommand.Unknown("newer", ""), SlashCommands.parse("/newer"))
    }

    @Test
    fun extraArgumentsOnNoArgCommandsAreRejected() {
        assertEquals(
            SlashCommand.InvalidArguments("new", "please"),
            SlashCommands.parse("/new please"),
        )
        assertEquals(
            SlashCommand.InvalidArguments("stop", "now"),
            SlashCommands.parse("/stop now"),
        )
        assertEquals(
            SlashCommand.InvalidArguments("compact", "force"),
            SlashCommands.parse("/compact force"),
        )
        assertEquals(
            SlashCommand.InvalidArguments("context", "1"),
            SlashCommands.parse("/context 1"),
        )
    }

    @Test
    fun suggestionsSuggestCanonicalCommands() {
        assertEquals(SlashCommands.COMMANDS, SlashCommands.suggestions(""))
        assertEquals(listOf("new"), SlashCommands.suggestions("/ne"))
        assertEquals(listOf("compact", "context"), SlashCommands.suggestions("co"))
        assertEquals(listOf("model", "memory"), SlashCommands.suggestions("/m"))
        assertEquals(emptyList<String>(), SlashCommands.suggestions("zzz"))
    }
}
