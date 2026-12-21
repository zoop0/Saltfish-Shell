package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import kotlin.math.roundToInt

private const val CHARGE_LIMIT_NODE = "/sys/class/power_supply/battery/charge_control_end_threshold"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargingLimitScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var supported by remember { mutableStateOf<Boolean?>(null) }
    var level by remember { mutableFloatStateOf(80f) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun readNode() {
        busy = true
        val result = runCatching {
            ShellCommandExecutor.execute(
                "if [ -f '$CHARGE_LIMIT_NODE' ]; then cat '$CHARGE_LIMIT_NODE'; else echo unsupported; fi",
                requireRoot = true,
            ).trim()
        }
        val value = result.getOrNull()
        supported = result.isSuccess && value != null && value != "unsupported" && value.toIntOrNull() != null
        if (supported == true) level = value!!.toFloat().coerceIn(50f, 100f)
        error = result.exceptionOrNull()?.message
        busy = false
    }

    LaunchedEffect(Unit) { readNode() }

    fun applyLimit(value: Int) {
        scope.launch {
            busy = true
            val result = runCatching {
                val readback = ShellCommandExecutor.execute(
                    "printf '%s' '$value' > '$CHARGE_LIMIT_NODE' && cat '$CHARGE_LIMIT_NODE'",
                    requireRoot = true,
                ).trim().toIntOrNull()
                check(readback == value) { "Charge limit verification failed: $readback" }
            }
            if (result.isSuccess) {
                Toast.makeText(context, context.getString(R.string.charging_limit_success, value), Toast.LENGTH_LONG).show()
                readNode()
            } else {
                error = result.exceptionOrNull()?.message
                busy = false
                Toast.makeText(context, context.getString(R.string.power_feature_failed, error.orEmpty()), Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.charging_limit_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = { TopBarBackButton(onClick = onBack) },
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (supported == true) {
                        Text(stringResource(R.string.charging_limit_level, level.roundToInt()),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Slider(value = level, onValueChange = { level = it }, valueRange = 50f..100f, enabled = !busy)
                        Text(stringResource(R.string.charging_limit_supported), style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(stringResource(R.string.charging_limit_unsupported), fontWeight = FontWeight.SemiBold)
                        error?.takeIf { it.isNotBlank() }?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Text(stringResource(R.string.charging_limit_warning),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { applyLimit(level.roundToInt()) }, enabled = supported == true && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.charging_limit_apply))
            }
            OutlinedButton(onClick = { applyLimit(100) }, enabled = supported == true && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.charging_limit_reset))
            }
            OutlinedButton(onClick = { scope.launch { readNode() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.power_refresh))
            }
        }
    }
}
