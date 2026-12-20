package com.sukisu.nova.ui.screen.scripts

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.ui.util.ShellCommandExecutor
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var command by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    var pendingCommand by rememberSaveable { mutableStateOf("") }

    fun executeConfirmed() {
        val input = pendingCommand.trim()
        if (input.isEmpty()) return
        confirmVisible = false
        scope.launch {
            running = true
            output = "$ $input\n"
            val result = runCatching { ShellCommandExecutor.execute(input) }
            output += if (result.isSuccess) {
                result.getOrNull().orEmpty().ifBlank { context.getString(R.string.terminal_no_output) }
            } else {
                context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty())
            }
            running = false
        }
    }

    val dangerousCommand = remember(pendingCommand) {
        listOf("rm -rf", "mkfs", "dd if=", "pm uninstall", "pm clear", "settings put", "setprop", "reboot", "poweroff", "wipe", "format", "fastboot")
            .any { pendingCommand.contains(it, ignoreCase = true) }
    }
    val backendLabel = if (AdbSessionManager.isConnected()) {
        stringResource(R.string.terminal_backend_adb)
    } else {
        stringResource(R.string.terminal_backend_root)
    }

    if (confirmVisible) {
        AlertDialog(
            onDismissRequest = { confirmVisible = false },
            title = { Text(stringResource(R.string.terminal_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.terminal_confirm_message))
                    Text(pendingCommand, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    if (dangerousCommand) {
                        Text(
                            stringResource(R.string.terminal_confirm_danger),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { executeConfirmed() }) {
                    Text(stringResource(R.string.terminal_confirm_execute))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmVisible = false }) {
                    Text(stringResource(R.string.terminal_cancel))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.terminal_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(backendLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Text(
                    stringResource(R.string.terminal_warning),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.terminal_input_hint)) },
                minLines = 2,
                maxLines = 4,
                enabled = !running,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { if (command.isBlank()) output = context.getString(R.string.terminal_empty) else { pendingCommand = command.trim(); confirmVisible = true } }, enabled = !running, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.terminal_run))
                }
                OutlinedButton(onClick = { output = "" }, enabled = !running, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.terminal_clear))
                }
            }
            Card(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                ) {
                    Text(
                        output.ifBlank { stringResource(R.string.terminal_no_output) },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
