package com.sukisu.nova.ui.util

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.ShellUptime
import kotlinx.coroutines.delay

/**
 * Observes the shared activation prefs and session connection so bottom navigation
 * and pager gating react immediately when Shell connects or drops.
 */
@Composable
fun rememberShellActivationActive(): Boolean {
    val context = LocalContext.current
    var active by remember { mutableStateOf(ShellActivation.isActive(context)) }
    fun refresh() {
        active = ShellActivation.isActive(context)
    }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    // The ADB session can drop without touching prefs; poll cheaply so the bottom
    // tab locks and an open Shell page leaves immediately on disconnect.
    LaunchedEffect(context) {
        while (true) {
            refresh()
            delay(1_000L)
        }
    }
    return active
}