package com.sukisu.nova.ui.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalCommandHistoryTest {
    @Test
    fun addsNewestFirstAndDeduplicates() {
        assertEquals(
            listOf("getprop ro.build.version.sdk", "id", "pwd"),
            TerminalCommandHistory.add(listOf("id", "pwd"), "getprop ro.build.version.sdk"),
        )
        assertEquals(
            listOf("pwd", "id"),
            TerminalCommandHistory.add(listOf("id", "pwd"), "pwd"),
        )
    }

    @Test
    fun trimsBlankCommandsAndBoundsHistory() {
        assertEquals(listOf("id"), TerminalCommandHistory.add(listOf("id"), "  "))
        val result = TerminalCommandHistory.add((1..60).map { "command-$it" }, "new-command")
        assertEquals(TerminalCommandHistory.MAX_ENTRIES, result.size)
        assertEquals("new-command", result.first())
    }

    @Test
    fun encodesAndDecodesCommandsSafely() {
        val commands = listOf("id", "printf '中文\\n'", "echo \"a,b\"")
        assertEquals(commands, TerminalCommandHistory.decode(TerminalCommandHistory.encode(commands)))
        assertEquals(emptyList<String>(), TerminalCommandHistory.decode("not-json"))
    }
}
