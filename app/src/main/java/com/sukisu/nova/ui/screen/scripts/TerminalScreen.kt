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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.getRootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var command by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }

    fun execute() {
        val input = command.trim()
        if (input.isEmpty()) {
            output = context.getString(R.string.terminal_empty)
            return
        }
        scope.launch {
            running = true
            output = "$ $input\n"
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (AdbSessionManager.isConnected()) {
                        AdbSessionManager.execute(input)
                    } else {
                        val shell = getRootShell()
                        val identity = shell.newJob().add("id -u").exec()
                        check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
                            context.getString(R.string.terminal_no_backend)
                        }
                        val response = shell.newJob().add(input).exec()
                        val combined = (response.out + response.err).joinToString("\n")
                        check(response.isSuccess) {
                            combined.ifBlank { context.getString(R.string.terminal_failed, "Root shell command failed") }
                        }
                        combined
                    }
                }
            }
            output += if (result.isSuccess) {
                result.getOrNull().orEmpty().ifBlank { context.getString(R.string.terminal_no_output) }
            } else {
                context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty())
            }
            running = false
        }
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
                Button(onClick = { execute() }, enabled = !running, modifier = Modifier.weight(1f)) {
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
