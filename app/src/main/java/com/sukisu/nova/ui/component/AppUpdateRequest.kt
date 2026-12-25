package com.sukisu.nova.ui.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One-shot manual update checks requested from the About page.
 * AppUpdateGate owns the network request and reports its result here.
 */
object AppUpdateRequest {
    sealed interface Status {
        data object Idle : Status
        data object Checking : Status
        data object Unsupported : Status
        data object NoUpdate : Status
        data class Available(val versionName: String) : Status
        data class Failed(val reason: String) : Status
    }

    var requestId by mutableIntStateOf(0)
        private set
    var status by mutableStateOf<Status>(Status.Idle)
        private set

    fun requestCheck() {
        status = Status.Checking
        requestId += 1
    }

    fun reportResult(result: Status) {
        status = result
    }
}
