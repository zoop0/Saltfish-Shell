package com.sukisu.nova.ui.screen.settings

import android.hardware.display.DisplayManager
import android.view.Display
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameHighPerformanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("saltfish_game_performance", 0) }
    val targets = listOf(144, 120, 90)
    val supportedRates = remember {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        display?.supportedModes?.map { it.refreshRate.roundToInt() }?.distinct()?.sortedDescending().orEmpty()
    }
    var selected by remember {
        mutableIntStateOf(targets.firstOrNull { target -> supportedRates.any { abs(it - target) <= 1 } } ?: 120)
    }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(prefs.getBoolean("saved", false)) }
    var status by remember { mutableStateOf<String?>(null) }
    var customHzInput by remember { mutableStateOf("") }

    fun apply() = applyRate(selected)

    fun applyRate(rate: Int) {
        if (supportedRates.none { abs(it - rate) <= 1 }) return
        scope.launch {
            busy = true
            val result = runCatching {
                if (!prefs.getBoolean("saved", false)) {
                    val oldPeak = ShellCommandExecutor.execute("settings get system peak_refresh_rate")
                    val oldMin = ShellCommandExecutor.execute("settings get system min_refresh_rate")
                    prefs.edit().putString("old_peak", oldPeak.trim()).putString("old_min", oldMin.trim())
                        .putBoolean("saved", true).apply()
                }
                ShellCommandExecutor.execute(
                    "settings put system peak_refresh_rate $rate.0 && settings put system min_refresh_rate $rate.0",
                )
                val verify = ShellCommandExecutor.execute("settings get system peak_refresh_rate").trim()
                check(verify.toFloatOrNull()?.let { abs(it - rate) < 1f } == true) {
                    "The system did not accept the requested refresh rate ($verify)"
                }
            }
            if (result.isSuccess) {
                saved = true
                status = context.getString(R.string.game_performance_applied, rate)
            } else {
                status = context.getString(R.string.power_feature_failed, result.exceptionOrNull()?.message.orEmpty())
            }
            busy = false
            Toast.makeText(context, status.orEmpty(), Toast.LENGTH_LONG).show()
        }
    }

    fun restore() {
        scope.launch {
            busy = true
            val result = runCatching {
                fun restoreCommand(key: String, value: String): String =
                    if (value.isBlank() || value == "null") "settings delete system $key"
                    else "settings put system $key '$value'"
                val peak = prefs.getString("old_peak", "null").orEmpty()
                val minimum = prefs.getString("old_min", "null").orEmpty()
                ShellCommandExecutor.execute(
                    restoreCommand("peak_refresh_rate", peak) + " && " +
                        restoreCommand("min_refresh_rate", minimum),
                )
                prefs.edit().putBoolean("saved", false).apply()
            }
            if (result.isSuccess) {
                saved = false
                status = context.getString(R.string.game_performance_restored)
            } else status = context.getString(R.string.power_feature_failed, result.exceptionOrNull()?.message.orEmpty())
            busy = false
            Toast.makeText(context, status.orEmpty(), Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.game_performance_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = { TopBarBackButton(onClick = onBack) },
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.game_performance_supported,
                        supportedRates.joinToString(" / ") { "$it Hz" }.ifBlank { "—" }),
                        style = MaterialTheme.typography.bodySmall)
                    targets.forEach { hz ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = selected == hz,
                                onClick = { selected = hz },
                                enabled = !busy && supportedRates.any { abs(it - hz) <= 1 },
                            )
                            Text(
                                stringResource(R.string.game_performance_rate, hz),
                                color = if (supportedRates.any { abs(it - hz) <= 1 }) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customHzInput,
                        onValueChange = { customHzInput = it },
                        label = { Text("自定义刷新率 Hz（需屏幕支持，如 144 / 120 / 90）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Text(stringResource(R.string.game_performance_warning),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            status?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = ::apply, enabled = !busy && supportedRates.any { abs(it - selected) <= 1 }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.game_performance_apply))
            }
            OutlinedButton(
                onClick = {
                    val hz = customHzInput.trim().toIntOrNull()
                    if (hz == null || supportedRates.none { abs(it - hz) <= 1 }) {
                        Toast.makeText(context, "该刷新率本机屏幕不支持（支持：${supportedRates.joinToString("/")}）", Toast.LENGTH_LONG).show()
                    } else {
                        selected = supportedRates.first { abs(it - hz) <= 1 }
                        applyRate(selected)
                    }
                },
                enabled = !busy && customHzInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("应用自定义刷新率") }
            OutlinedButton(onClick = ::restore, enabled = !busy && saved, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.game_performance_restore))
            }
        }
    }
}
