package com.sukisu.nova.data.repository

import android.content.Context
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

data class CommandCategory(
    val id: String,
    val title: String,
)

data class CommandInstruction(
    val id: String,
    val title: String,
    val command: String,
    val description: String = "",
    val steps: List<String> = emptyList(),
    val categoryId: String = "",
    val official: Boolean = false,
    val modifiesSystem: Boolean = false,
    val updatedAt: Long = 0L,
)

data class CommandStoreState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val items: List<CommandInstruction> = emptyList(),
    val categories: List<CommandCategory> = emptyList(),
    val error: String? = null,
)

/** First-entry agreement for the command store, stored on-device like the theme store. */
object CommandStoreConsent {
    private const val PREFS = "saltfish_command_store"
    private const val KEY_ACCEPTED = "agreement_accepted"

    fun isAccepted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACCEPTED, false)

    fun accept(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACCEPTED, true)
            .apply()
    }
}

/**
 * Process-wide cache for the backend instruction store. The catalog is fetched
 * once per entry (and refreshed when the screen resumes); switching UI themes or
 * returning from other pages never loses the last successful snapshot.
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
        result.onSuccess { payload ->
            _state.value = CommandStoreState(
                loading = false,
                loaded = true,
                items = payload.first,
                categories = payload.second,
                error = null,
            )
        }.onFailure { error ->
            _state.value = _state.value.copy(
                loading = false,
                error = error.message?.takeIf { it.isNotBlank() } ?: "指令商店连接失败",
            )
        }
    }

    private suspend fun fetch(): Pair<List<CommandInstruction>, List<CommandCategory>> =
        withContext(Dispatchers.IO) {
            val request = TianaBackend.request("/instructions").build()
            ksuApp.okhttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val raw = response.body.string()
                parseAll(raw)
            }
        }

    internal fun parse(raw: String): List<CommandInstruction> = parseAll(raw).first

    internal fun parseAll(raw: String): Pair<List<CommandInstruction>, List<CommandCategory>> {
        val root = Json.parseToJsonElement(raw).jsonObject
        val categories = (root["categories"]?.jsonArray ?: emptyList()).mapNotNull { element ->
            runCatching {
                val item = element.jsonObject
                val title = item["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (title.isEmpty()) return@runCatching null
                CommandCategory(
                    id = item["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    title = title,
                )
            }.getOrNull()
        }
        val array = root["items"]?.jsonArray ?: return emptyList<CommandInstruction>() to categories
        val items = array.mapNotNull { element ->
            runCatching {
                val item = element.jsonObject
                val title = item["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val command = item["command"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (title.isEmpty() || command.isEmpty()) return@runCatching null
                val steps = (item["steps"]?.jsonArray ?: emptyList()).mapNotNull { step ->
                    step.jsonPrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
                CommandInstruction(
                    id = item["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    title = title,
                    command = command,
                    description = item["description"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                    steps = steps,
                    categoryId = item["categoryId"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                    official = item["official"]?.jsonPrimitive?.booleanOrNull ?: false,
                    modifiesSystem = item["modifiesSystem"]?.jsonPrimitive?.booleanOrNull ?: false,
                    updatedAt = item["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }.getOrNull()
        }
        return items to categories
    }
}