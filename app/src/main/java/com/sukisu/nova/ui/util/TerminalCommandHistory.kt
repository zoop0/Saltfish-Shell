package com.sukisu.nova.ui.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** Small bounded history store; commands are kept locally and never uploaded. */
object TerminalCommandHistory {
    const val MAX_ENTRIES = 50

    fun decode(raw: String): List<String> = runCatching {
        Json.parseToJsonElement(raw).jsonArray
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
            .distinct()
            .take(MAX_ENTRIES)
    }.getOrDefault(emptyList())

    fun encode(commands: List<String>): String =
        JsonArray(commands.take(MAX_ENTRIES).map(::JsonPrimitive)).toString()

    fun add(existing: List<String>, command: String): List<String> {
        val normalized = command.trim()
        if (normalized.isEmpty()) return existing.take(MAX_ENTRIES)
        return (listOf(normalized) + existing.filterNot { it == normalized })
            .take(MAX_ENTRIES)
    }
}
