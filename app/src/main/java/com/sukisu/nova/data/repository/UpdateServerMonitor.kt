package com.sukisu.nova.data.repository

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.ksuApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 主应用实时连接后台的状态；离线时只更新状态，不阻塞 App 任何功能。 */
data class UpdateServerState(
    val connected: Boolean? = null,
    val latestVersion: String = BuildConfig.VERSION_NAME,
    val checkedAt: Long = 0L,
)

object UpdateServerMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(UpdateServerState())
    val state: StateFlow<UpdateServerState> = _state.asStateFlow()

    @Volatile
    private var started = false

    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
        }
        val appContext = context.applicationContext
        scope.launch {
            while (isActive) {
                probeOnce(appContext)
                delay(if (_state.value.connected == true) 8_000L else 4_000L)
            }
        }
    }

    /** 手动点击更新检测后立即刷新一次连接状态。 */
    fun refresh(context: Context) {
        scope.launch { probeOnce(context.applicationContext) }
    }

    private suspend fun probeOnce(context: Context) {
        val result = runCatching {
            val client = ksuApp.okhttpClient.newBuilder()
                .callTimeout(5_000, TimeUnit.MILLISECONDS)
                .connectTimeout(4_000, TimeUnit.MILLISECONDS)
                .readTimeout(4_000, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(TianaBackend.request("/manifest/stable").build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body.string().takeIf { it.isNotBlank() } ?: return@use ""
                val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                root?.get("versionName")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            }
        }.getOrNull()

        val wasConnected = _state.value.connected
        if (result != null) {
            val latest = result.ifBlank { _state.value.latestVersion.ifBlank { BuildConfig.VERSION_NAME } }
            _state.update {
                it.copy(
                    connected = true,
                    latestVersion = latest.removePrefix("v").removePrefix("V"),
                    checkedAt = System.currentTimeMillis(),
                )
            }
            if (wasConnected != true) {
                mainHandler.post {
                    Toast.makeText(context, "服务器连接成功", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            _state.update {
                it.copy(
                    connected = false,
                    checkedAt = System.currentTimeMillis(),
                )
            }
        }
    }
}
