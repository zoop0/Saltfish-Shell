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
    var requestId by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("")
        private set

    fun requestCheck() {
        status = "正在检查更新…"
        requestId += 1
    }

    fun reportResult(message: String) {
        status = message
    }
}
