package com.sukisu.nova.adb

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

data class SavedAdbConnection(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val lastConnectedAt: Long,
    val isOwnDevice: Boolean = true,
)

/**
 * Persistent "pairing record" list shown on the wireless debugging panel,
 * modelled after aShell You's saved own-device item. Tapping a record starts
 * an automatic reconnect (mDNS re-discovers the port if adbd rotated it).
 * Legacy single-endpoint keys are kept in sync for the home auto-reconnect.
 */
object AdbSavedConnections {
    private const val KEY_DEVICES = "devices_json"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_NAME = "name"
    private const val KEY_SAVED_AT = "saved_at"
    private const val KEY_SERIAL = "serial"
    const val SELF_DEVICE_ID = "self"

    private val lock = Any()

    fun ownDeviceName(): String {
        val maker = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        if (model.isBlank()) return "Android 设备"
        if (maker.isNotBlank() && !model.startsWith(maker, ignoreCase = true)) {
            return "$maker $model"
        }
        return model
    }

    fun load(context: Context): List<SavedAdbConnection> = synchronized(lock) {
        val prefs = context.getSharedPreferences(AdbPairingService.SAVED_PREFS, Context.MODE_PRIVATE)
        val parsed = parse(prefs.getString(KEY_DEVICES, null))
        if (parsed.isNotEmpty()) return@synchronized parsed.sortedByDescending { it.lastConnectedAt }
        // Migrate the legacy single saved endpoint into the record list.
        val host = prefs.getString(KEY_HOST, null)?.takeIf { it.isNotBlank() }
        val port = prefs.getInt(KEY_PORT, -1)
        if (host == null || port !in 1..65535) return@synchronized emptyList()
        val legacy = SavedAdbConnection(
            id = SELF_DEVICE_ID,
            name = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: ownDeviceName(),
            host = host,
            port = port,
            lastConnectedAt = prefs.getLong(KEY_SAVED_AT, 0L),
        )
        persistLocked(context, listOf(legacy))
        listOf(legacy)
    }

    fun saveVerified(
        context: Context,
        host: String,
        port: Int,
        now: Long = System.currentTimeMillis(),
    ): SavedAdbConnection = synchronized(lock) {
        val prefs = context.getSharedPreferences(AdbPairingService.SAVED_PREFS, Context.MODE_PRIVATE)
        val devices = load(context).toMutableList()
        val existing = devices.firstOrNull { it.id == SELF_DEVICE_ID }
            ?: devices.firstOrNull { it.host == host && it.port == port }
        val updated = SavedAdbConnection(
            id = existing?.id ?: SELF_DEVICE_ID,
            name = existing?.name?.takeIf { it.isNotBlank() } ?: ownDeviceName(),
            host = host,
            port = port,
            lastConnectedAt = now,
            isOwnDevice = true,
        )
        devices.removeAll { it.id == updated.id || (it.host == host && it.port == port) }
        devices.add(0, updated)
        persistLocked(context, devices.take(MAX_RECORDS))
        updated
    }

    fun remove(context: Context, id: String) = synchronized(lock) {
        val remaining = load(context).filterNot { it.id == id }
        persistLocked(context, remaining)
        Unit
    }

    fun clear(context: Context) = synchronized(lock) {
        val prefs = context.getSharedPreferences(AdbPairingService.SAVED_PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        Unit
    }

    fun savedEndpoints(context: Context): List<Pair<String, Int>> =
        load(context).map { it.host to it.port }.distinct()

    private fun persistLocked(context: Context, devices: List<SavedAdbConnection>) {
        val array = JSONArray()
        devices.forEach { device ->
            array.put(JSONObject().apply {
                put("id", device.id)
                put("name", device.name)
                put("host", device.host)
                put("port", device.port)
                put("lastConnectedAt", device.lastConnectedAt)
                put("isOwnDevice", device.isOwnDevice)
            })
        }
        val prefs = context.getSharedPreferences(AdbPairingService.SAVED_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit().putString(KEY_DEVICES, array.toString())
        val latest = devices.firstOrNull()
        if (latest != null) {
            editor.putString(KEY_HOST, latest.host)
                .putInt(KEY_PORT, latest.port)
                .putString(KEY_NAME, latest.name)
                .putLong(KEY_SAVED_AT, latest.lastConnectedAt)
        } else {
            editor.remove(KEY_HOST).remove(KEY_PORT).remove(KEY_NAME).remove(KEY_SAVED_AT)
        }
        editor.commit()
    }

    private fun parse(raw: String?): List<SavedAdbConnection> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val id = obj.optString("id").ifBlank { SELF_DEVICE_ID }
                    val host = obj.optString("host")
                    val port = obj.optInt("port", -1)
                    if (host.isBlank() || port !in 1..65535) continue
                    add(
                        SavedAdbConnection(
                            id = id,
                            name = obj.optString("name").ifBlank { ownDeviceName() },
                            host = host,
                            port = port,
                            lastConnectedAt = obj.optLong("lastConnectedAt", 0L),
                            isOwnDevice = obj.optBoolean("isOwnDevice", true),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private const val MAX_RECORDS = 5
}