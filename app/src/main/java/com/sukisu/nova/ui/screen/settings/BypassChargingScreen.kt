package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.ShellCommandExecutor
import kotlinx.coroutines.launch

private val BYPASS_NODES = listOf(
    "/sys/class/power_supply/battery/bypass_charging",
    "/sys/class/power_supply/battery/bypass_charger",
    "/sys/class/power_supply/battery/charge_bypass",
    "/sys/class/power_supply/main/bypass_charging",
)

private data class BypassNode(val path: String, val value: String) {
    private val normalized get() = value.trim().lowercase()
    val isBooleanControl: Boolean get() = normalized in setOf("0", "1", "y", "n", "yes", "no", "true", "false", "enabled", "disabled", "on", "off")
    val enabled: Boolean get() = normalized in setOf("1", "y", "yes", "true", "enabled", "on")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BypassChargingScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var node by remember { mutableStateOf<BypassNode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        busy = true
        val result = runCatching {
            val paths = BYPASS_NODES.joinToString(" ") { "'$it'" }
            val output = ShellCommandExecutor.execute(
                "for p in $paths; do if [ -f \"\$p\" ]; then v=\$(cat \"\$p\" 2>/dev/null); printf '%s|%s\\n' \"\$p\" \"\$v\"; fi; done",
                requireRoot = true,
            )
            output.lineSequence().mapNotNull { line ->
                if (!line.contains('|')) return@mapNotNull null
                val parts = line.split('|', limit = 2)
                BypassNode(parts[0].trim(), parts.getOrElse(1) { "" }.trim())
            }.firstOrNull { it.isBooleanControl }
        }
        node = result.getOrNull()
        error = result.exceptionOrNull()?.message
        busy = false
    }

    LaunchedEffect(Unit) { refresh() }

    fun setBypass(enabled: Boolean) {
        val current = node ?: return
        scope.launch {
            busy = true
            val old = current.value.trim()
            val value = when {
                old.equals("y", true) || old.equals("n", true) -> if (enabled) "Y" else "N"
                old.equals("yes", true) || old.equals("no", true) -> if (enabled) "yes" else "no"
                old.equals("true", true) || old.equals("false", true) -> enabled.toString()
                old.equals("on", true) || old.equals("off", true) -> if (enabled) "on" else "off"
                old.equals("enabled", true) || old.equals("disabled", true) -> if (enabled) "enabled" else "disabled"
                else -> if (enabled) "1" else "0"
            }
            val result = runCatching {
                val path = current.path
                val readback = ShellCommandExecutor.execute(
                    "printf '%s' '$value' > '$path' && cat '$path'",
                    requireRoot = true,
                ).trim()
                check(readback.equals(value, true)) { "Kernel did not accept the bypass value (read back: $readback)" }
            }
            if (result.isSuccess) refresh() else {
                error = result.exceptionOrNull()?.message
                busy = false
                Toast.makeText(context, context.getString(R.string.power_feature_failed, error.orEmpty()), Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.bypass_charging_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = { TopBarBackButton(onClick = onBack) },
        )
    }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.bypass_charging_desc), style = MaterialTheme.typography.bodySmall)
                    if (node != null && node!!.isBooleanControl) {
                        Text(node!!.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (node!!.enabled) stringResource(R.string.bypass_charging_enabled) else stringResource(R.string.bypass_charging_disabled),
                                    fontWeight = FontWeight.SemiBold)
                                Text(stringResource(R.string.power_current_value, node!!.value),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = node!!.enabled, enabled = !busy, onCheckedChange = ::setBypass)
                        }
                    } else {
                        Text(stringResource(R.string.bypass_charging_unsupported), fontWeight = FontWeight.SemiBold)
                        error?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            Text(stringResource(R.string.bypass_charging_warning),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { scope.launch { refresh() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.power_refresh))
            }
        }
    }
}
