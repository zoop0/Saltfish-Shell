package com.sukisu.nova.ui.screen.settings

import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerformanceBoostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val performancePrefs = remember { context.getSharedPreferences("saltfish_performance", 0) }
    val currentBootCount = remember {
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    }
    val storedBootCount = performancePrefs.getInt("boot_count", -1)
    val storedEnabled = performancePrefs.getBoolean("enabled", false)
    val initialEnabled = storedEnabled &&
        ((currentBootCount < 0 && storedBootCount < 0) || storedBootCount == currentBootCount)
    LaunchedEffect(storedEnabled, initialEnabled) {
        if (storedEnabled && !initialEnabled) {
            performancePrefs.edit().putBoolean("enabled", false).apply()
        }
    }
    var enabled by remember { mutableStateOf(initialEnabled) }

    fun apply(enabledNow: Boolean) {
        scope.launch {
            busy = true
            val result = runCatching { PerformanceModeManager.setEnabled(enabledNow) }
            if (result.isSuccess) {
                enabled = enabledNow
                performancePrefs.edit()
                    .putBoolean("enabled", enabledNow)
                    .putInt("boot_count", currentBootCount)
                    .apply()
                Toast.makeText(
                    context,
                    context.getString(if (enabledNow) R.string.performance_enabled else R.string.performance_disabled),
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                Toast.makeText(
                    context,
                    context.getString(R.string.performance_failed, result.exceptionOrNull()?.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.performance_title)) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (enabled) stringResource(R.string.performance_enabled) else stringResource(R.string.performance_disabled),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.performance_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = { apply(true) },
                enabled = !busy && !enabled,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.performance_enable)) }
            OutlinedButton(
                onClick = { apply(false) },
                enabled = !busy && enabled,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.performance_disable)) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private object PerformanceModeManager {
    suspend fun setEnabled(enabled: Boolean) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "Fixed performance mode requires Android 11 or later"
        }
        val help = ShellCommandExecutor.execute("cmd power help")
        check(help.contains("set-fixed-performance-mode-enabled")) {
            "This device does not expose fixed performance mode"
        }
        val command = "cmd power set-fixed-performance-mode-enabled " + if (enabled) "true" else "false"
        val output = ShellCommandExecutor.execute(command)
        check(!output.contains("unknown command", ignoreCase = true) &&
            !output.contains("error:", ignoreCase = true) &&
            !output.contains("permission denial", ignoreCase = true)) {
            output.ifBlank { "Power service rejected the performance mode request" }
        }
    }
}
