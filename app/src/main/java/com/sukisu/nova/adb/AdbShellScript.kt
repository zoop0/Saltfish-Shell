package com.sukisu.nova.adb

/**
 * Converts editor text into one explicit sh -c command.
 *
 * Never pass an editor's multiline text as the adbd service command itself:
 * shell,v2 expects one service command and the script must be parsed by sh.
 */
object AdbShellScript {
    fun normalize(script: String): String {
        val withoutBom = script.removePrefix("\uFEFF")
        val lines = withoutBom.split("\n")
        val first = lines.firstOrNull().orEmpty().removeSuffix("\r")
        val body = if (first.trimStart().startsWith("#!") && lines.size > 1) {
            lines.drop(1).joinToString("\n")
        } else if (first.trimStart().startsWith("#!")) {
            ""
        } else {
            withoutBom
        }
        return body.trimEnd('\r')
    }

    /** POSIX single-quote escaping: ' becomes '\'' inside a single-quoted word. */
    fun quotePosix(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun adbCommand(script: String): String {
        val body = normalize(script)
        require(body.isNotBlank()) { "Script cannot be empty" }
        return "/system/bin/sh -c " + quotePosix(body)
    }
}
