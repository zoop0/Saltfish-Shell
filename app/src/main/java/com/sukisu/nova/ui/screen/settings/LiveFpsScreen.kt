package com.sukisu.nova.ui.screen.settings

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Process
import android.provider.Settings
import android.view.Display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveFpsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var usageGranted by remember { mutableStateOf(hasUsageAccess(context)) }
    var monitoring by remember { mutableStateOf(false) }
    var fps by remember { mutableStateOf<Int?>(null) }
    var foregroundPackage by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val displayRate = remember {
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        usageGranted = hasUsageAccess(context)
    }

    LaunchedEffect(monitoring, usageGranted) {
        if (!monitoring || !usageGranted) return@LaunchedEffect
        while (isActive) {
            if (!AdbSessionManager.isConnected()) {
                error = context.getString(R.string.live_fps_shell_required)
                fps = null
                delay(1200)
                continue
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val packageName = checkNotNull(foregroundPackageName(context)) { "No foreground app was detected" }
                    val layerList = ShellCommandExecutor.execute("dumpsys SurfaceFlinger --list")
                    val layer = checkNotNull(layerList.lineSequence().lastOrNull { it.contains(packageName) }) {
                        "SurfaceFlinger did not expose a layer for $packageName"
                    }
                    val quoted = "'" + layer.replace("'", "'\\''") + "'"
                    val latency = ShellCommandExecutor.execute("dumpsys SurfaceFlinger --latency $quoted")
                    val now = System.nanoTime()
                    val timestamps = latency.lineSequence().drop(1).mapNotNull { line ->
                        line.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull()
                    }.filter { it > 0L }
                    val frames = timestamps.count { it <= now && it >= now - 1_000_000_000L }
                    packageName to frames
                }
            }
            if (result.isSuccess) {
                foregroundPackage = result.getOrNull()?.first
                fps = result.getOrNull()?.second
                error = null
            } else {
                fps = null
                error = result.exceptionOrNull()?.message
            }
            delay(1000)
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.live_fps_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = { TopBarBackButton(onClick = onBack) },
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.live_fps_value, fps?.toString() ?: "—"),
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.live_fps_display_rate,
                        displayRate?.let { String.format(Locale.US, "%.0f Hz", it) } ?: "—"),
                        style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.live_fps_foreground, foregroundPackage ?: "—"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
            Text(stringResource(R.string.live_fps_desc),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!usageGranted) {
                Button(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.live_fps_grant_usage))
                }
            } else {
                Button(onClick = { monitoring = !monitoring }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (monitoring) R.string.live_fps_stop else R.string.live_fps_start))
                }
            }
            OutlinedButton(onClick = { monitoring = false; fps = null; error = null }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.power_refresh))
            }
        }
    }
}

private fun hasUsageAccess(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    return appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
}

private fun foregroundPackageName(context: Context): String? {
    val manager = context.getSystemService(UsageStatsManager::class.java) ?: return null
    val now = System.currentTimeMillis()
    val events = manager.queryEvents(now - 30_000, now)
    val event = UsageEvents.Event()
    var packageName: String? = null
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
            event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
        ) packageName = event.packageName
    }
    return packageName
}
