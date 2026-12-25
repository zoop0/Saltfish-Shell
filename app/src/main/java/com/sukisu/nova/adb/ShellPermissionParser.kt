package com.sukisu.nova.adb

/**
 * Parses `dumpsys package <pkg>` permission state across AOSP / OEM builds.
 *
 * Supported layouts include:
 *  - Android 7-15: `android.permission.CAMERA: granted=true, flags=[ USER_SET ]`
 *  - multi-user dumps with a `User 0:` section (prefers user 0 when present)
 *  - HarmonyOS / OEM builds that add spaces around `=` or indent the keys
 *  - runtime permission blocks separated from install permissions
 */
object ShellPermissionParser {
    private val userHeader = Regex("""^\s*User\s+(\d+):""")
    private val entry = Regex(
        """^\s*([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)\s*:\s*granted\s*=\s*(true|false)\b""",
    )
    private val sectionHeader = Regex("""^\s*([A-Za-z][A-Za-z /_-]*permissions)\s*:\s*$""", RegexOption.IGNORE_CASE)

    fun parseGrantedStates(dump: String): Map<String, Boolean> {
        if (dump.isBlank()) return emptyMap()
        val lines = dump.lineSequence().toList()
        val userSections = linkedMapOf<Int, MutableList<String>>()
        var currentUser: Int? = null
        var sawUserHeader = false
        for (line in lines) {
            val header = userHeader.find(line)
            if (header != null) {
                sawUserHeader = true
                currentUser = header.groupValues[1].toIntOrNull()
                if (currentUser != null) userSections.getOrPut(currentUser!!) { mutableListOf() }
                continue
            }
            currentUser?.let { user -> userSections.getOrPut(user) { mutableListOf() }.add(line) }
        }
        if (sawUserHeader) {
            val userZero = userSections[0]
            if (userZero != null) {
                val parsed = parseSection(userZero)
                if (parsed.isNotEmpty()) return parsed
            }
            return emptyMap()
        }
        return parseSection(lines)
    }

    internal fun parseSection(lines: List<String>): Map<String, Boolean> {
        val runtime = linkedMapOf<String, Boolean>()
        val all = linkedMapOf<String, Boolean>()
        var inRuntime = false
        var sawRuntimeSection = false
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.equals("runtime permissions:", ignoreCase = true)) {
                inRuntime = true
                sawRuntimeSection = true
                continue
            }
            val section = sectionHeader.matchEntire(trimmed)
            if (section != null) {
                val name = section.groupValues[1].lowercase()
                inRuntime = name.contains("runtime")
                continue
            }
            val match = entry.find(line) ?: continue
            val permission = match.groupValues[1]
            val granted = match.groupValues[2].equals("true", ignoreCase = true)
            all[permission] = granted
            if (inRuntime) runtime[permission] = granted
        }
        return if (sawRuntimeSection && runtime.isNotEmpty()) runtime else all
    }

    /**
     * Extracts a single permission's state, tolerating malformed/garbled lines.
     * Returns null when the dump does not mention the permission at all.
     */
    fun parsePermission(dump: String, permission: String): Boolean? =
        parseGrantedStates(dump)[permission]
}