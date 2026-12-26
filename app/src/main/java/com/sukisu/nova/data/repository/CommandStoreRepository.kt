package com.sukisu.nova.data.repository

import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class CommandInstruction(
    val id: String,
    val title: String,
    val command: String,
    val description: String = "",
    val modifiesSystem: Boolean = false,
    val updatedAt: Long = 0L,
)

data class CommandStoreState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val items: List<CommandInstruction> = emptyList(),
    val error: String? = null,
)

/**
 * Process-wide cache for the backend instruction store. The catalog is fetched
 * once per process; switching UI themes/activities never re-initializes it.
 */
object CommandStoreRepository {
    private val _state = MutableStateFlow(CommandStoreState())
    val state: StateFlow<CommandStoreState> = _state.asStateFlow()

    suspend fun ensureLoaded(force: Boolean = false) {
        if (_state.value.loaded && !force) return
        refresh()
    }

    suspend fun refresh() {
        _state.value = _state.value.copy(loading = true, error = null)
        val result = runCatching { fetch() }
        result.onSuccess { items ->
            _state.value = CommandStoreState(loading = false, loaded = true, items = items, error = null)
        }.onFailure { error ->
            _state.value = _state.value.copy(
                loading = false,
                error = error.message?.takeIf { it.isNotBlank() } ?: "指令商店连接失败",
            )
        }
    }

    private suspend fun fetch(): List<CommandInstruction> = withContext(Dispatchers.IO) {
        val request = TianaBackend.request("/instructions").build()
        ksuApp.okhttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val raw = response.body.string()
            parse(raw)
        }
    }

    internal fun parse(raw: String): List<CommandInstruction> {
        val root = Json.parseToJsonElement(raw).jsonObject
        val array = root["items"]?.jsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            runCatching {
                val item = element.jsonObject
                val title = item["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val command = item["command"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (title.isEmpty() || command.isEmpty()) return@runCatching null
                CommandInstruction(
                    id = item["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    title = title,
                    command = command,
                    description = item["description"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                    modifiesSystem = item["modifiesSystem"]?.jsonPrimitive?.booleanOrNull ?: false,
                    updatedAt = item["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }.getOrNull()
        }
    }
}