package com.sukisu.nova.data.repository

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Shared in-process state for the user's opt-in beta update channel.
 * The preference is local to this installation and never changes the stable manifest.
 */
object AppUpdateChannelPreference {
    private const val PREFS_NAME = "saltfish_update_channel"
    private const val KEY_BETA_ENABLED = "beta_enabled"

    var betaEnabled by mutableStateOf(false)
        private set

    fun load(context: Context): Boolean {
        betaEnabled = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BETA_ENABLED, false)
        return betaEnabled
    }

    fun setBetaEnabled(context: Context, enabled: Boolean) {
        betaEnabled = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BETA_ENABLED, enabled)
            .apply()
    }
}
