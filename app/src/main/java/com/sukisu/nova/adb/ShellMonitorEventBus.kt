package com.sukisu.nova.adb

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class ShellMonitorEvent(
    val timestamp: Long,
    val channel: String,
    val message: String,
    val isError: Boolean = false,
)

object ShellMonitorEventBus {
    private val mutableEvents = MutableSharedFlow<ShellMonitorEvent>(
        // Keep a short tail so opening the monitor page shows recent connection
        // and command activity instead of appearing empty until the next event.
        replay = 100,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = mutableEvents.asSharedFlow()

    fun publish(channel: String, message: String, isError: Boolean = false) {
        if (message.isBlank()) return
        mutableEvents.tryEmit(
            ShellMonitorEvent(
                timestamp = System.currentTimeMillis(),
                channel = channel,
                message = message,
                isError = isError,
            ),
        )
    }
}
