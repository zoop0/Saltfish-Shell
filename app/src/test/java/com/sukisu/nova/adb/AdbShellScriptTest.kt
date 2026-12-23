package com.sukisu.nova.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbShellScriptTest {
    @Test
    fun wrapsMultilineScriptInSingleShellCommand() {
        val script = "mkdir -p /sdcard/指令已完成\necho \"执行成功，ID: \$(id)\""
        val command = AdbShellScript.adbCommand(script)
        assertTrue(command.startsWith("/system/bin/sh -c '"))
        assertTrue(command.contains("\n"))
        assertTrue(command.endsWith("'"))
    }

    @Test
    fun removesOnlyLeadingShebang() {
        val command = AdbShellScript.adbCommand("#!/system/bin/sh\necho hello")
        assertEquals("/system/bin/sh -c 'echo hello'", command)
    }

    @Test
    fun escapesSingleQuotesWithoutLosingScriptContent() {
        val command = AdbShellScript.adbCommand("echo 'hello'")
        assertEquals("/system/bin/sh -c 'echo '\\''hello'\\'''", command)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShebangOnlyInput() {
        AdbShellScript.adbCommand("#!/bin/sh")
    }
}
