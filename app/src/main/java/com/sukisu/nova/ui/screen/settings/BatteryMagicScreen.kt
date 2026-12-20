package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import com.sukisu.nova.ui.util.getRootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatteryMagicScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var level by remember { mutableFloatStateOf(80f) }
    var status by remember { mutableIntStateOf(3) }
    var busy by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.battery_magic_title)) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.battery_magic_level, level.roundToInt()),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Slider(value = level, onValueChange = { level = it }, valueRange = 0f..100f)
                    Text(stringResource(R.string.battery_magic_status),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusChoice(stringResource(R.string.battery_magic_charging), status == 2,
                            Modifier.weight(1f)) { status = 2 }
                        StatusChoice(stringResource(R.string.battery_magic_discharging), status == 3,
                            Modifier.weight(1f)) { status = 3 }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusChoice(stringResource(R.string.battery_magic_not_charging), status == 4,
                            Modifier.weight(1f)) { status = 4 }
                        StatusChoice(stringResource(R.string.battery_magic_full), status == 5,
                            Modifier.weight(1f)) { status = 5; level = 100f }
                    }
                }
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Text(stringResource(R.string.battery_magic_warning),
                    modifier = Modifier.padding(18.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        val result = runCatching { BatterySimulationManager.apply(level.roundToInt(), status) }
                        if (result.isSuccess) {
                            Toast.makeText(context, context.getString(R.string.battery_magic_success), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context,
                                context.getString(R.string.battery_magic_failed, result.exceptionOrNull()?.message.orEmpty()),
                                Toast.LENGTH_LONG).show()
                        }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.battery_magic_apply)) }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        val result = runCatching { BatterySimulationManager.reset() }
                        if (result.isSuccess) {
                            Toast.makeText(context, context.getString(R.string.battery_magic_reset_success), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context,
                                context.getString(R.string.battery_magic_failed, result.exceptionOrNull()?.message.orEmpty()),
                                Toast.LENGTH_LONG).show()
                        }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.battery_magic_reset)) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StatusChoice(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = !selected,
    ) { Text(title) }
}

private object BatterySimulationManager {
    suspend fun apply(level: Int, status: Int) = withContext(Dispatchers.IO) {
        require(level in 0..100) { "Battery level must be between 0 and 100" }
        require(status in setOf(2, 3, 4, 5)) { "Unsupported battery status" }
        val shell = getRootShell()
        val identity = shell.newJob().add("id -u").exec()
        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
            "Root permission was not granted"
        }
        val ac = if (status == 2 || status == 5) 1 else 0
        val commands = listOf(
            "dumpsys battery set level $level",
            "dumpsys battery set status $status",
            "dumpsys battery set ac $ac",
            "dumpsys battery set usb 0",
            "dumpsys battery set wireless 0",
        ).joinToString(" && ")
        val result = shell.newJob().add(commands).exec()
        check(result.isSuccess) {
            result.err.joinToString("\n").ifBlank { "dumpsys battery simulation is not supported" }
        }
        val verify = shell.newJob().add("dumpsys battery").exec()
        check(verify.isSuccess && verify.out.any { it.trim().equals("level: $level", ignoreCase = true) }) {
            "Battery state verification failed"
        }
    }

    suspend fun reset() = withContext(Dispatchers.IO) {
        val shell = getRootShell()
        val identity = shell.newJob().add("id -u").exec()
        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
            "Root permission was not granted"
        }
        val result = shell.newJob().add("dumpsys battery reset").exec()
        check(result.isSuccess) {
            result.err.joinToString("\n").ifBlank { "Unable to restore real battery state" }
        }
    }
}
