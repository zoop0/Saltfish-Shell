package com.sukisu.nova.ui.screen.scripts

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbClient
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.adb.ShellPostActivation
import com.sukisu.nova.ui.util.AllFilesAccess
import com.sukisu.nova.ui.util.AllFilesAccessCard
import com.sukisu.nova.ui.util.TerminalCommandHistory
import com.sukisu.nova.ui.util.rememberAllFilesAccessGranted
import com.sukisu.nova.ui.util.rememberAllFilesAccessRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(onBack: () -> Unit, runStartupCheck: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var command by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var stopRequested by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    var pendingCommand by rememberSaveable { mutableStateOf("") }
    var startupDone by rememberSaveable { mutableStateOf(!runStartupCheck) }
    // Keep the buffer inside the SaveableStateRegistry limit: an unbounded
    // terminal transcript ends in a TransactionTooLargeException on rotation or
    // process death, so only the tail is retained.
    LaunchedEffect(output) {
        if (output.length > MAX_TERMINAL_OUTPUT_CHARS) {
            output = output.takeLast(MAX_TERMINAL_OUTPUT_CHARS)
        }
    }
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    val allFilesGranted = rememberAllFilesAccessGranted()
    val requestAllFiles = rememberAllFilesAccessRequester()
    LaunchedEffect(allFilesGranted, shellConnected) {
        if (!allFilesGranted && shellConnected) {
            AllFilesAccess.tryGrantViaShell(context)
        }
    }
    val historyPrefs = remember(context) { context.getSharedPreferences("saltfish_terminal", 0) }
    val commandHistory = remember(historyPrefs) {
        mutableStateListOf<String>().apply {
            addAll(TerminalCommandHistory.decode(historyPrefs.getString("command_history", null).orEmpty()))
        }
    }
    var historyMenuExpanded by remember { mutableStateOf(false) }

    fun recordCommandHistory(value: String) {
        val updated = TerminalCommandHistory.add(commandHistory.toList(), value)
        commandHistory.clear()
        commandHistory.addAll(updated)
        historyPrefs.edit().putString("command_history", TerminalCommandHistory.encode(updated)).apply()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellConnected = AdbSessionManager.isConnected()
    }

    LaunchedEffect(runStartupCheck) {
        if (!runStartupCheck) return@LaunchedEffect
        val diagnostic = "id -u && getprop ro.build.version.sdk && getprop ro.build.version.release"
        command = diagnostic
        pendingCommand = diagnostic
        running = true
        output = "$ $diagnostic\n"
        if (!AdbSessionManager.isConnected()) {
            output += context.getString(R.string.terminal_auto_check_no_permission)
            output += "\n\n" + context.getString(R.string.terminal_android10_requires_external)
            running = false
            startupDone = true
            return@LaunchedEffect
        }
        val result = runCatching { AdbSessionManager.execute(diagnostic) }
        if (result.isSuccess) {
            val details = result.getOrNull().orEmpty()
            output += details.ifBlank { context.getString(R.string.terminal_no_output) }
            val uid = details.lineSequence().firstOrNull()?.trim()
            val backend = if (uid == "2000" && AdbSessionManager.isConnected()) "adb_shell" else null
            if (backend != null) {
                val currentBoot = runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                }.getOrDefault(-1)
                val activationPrefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
                activationPrefs.edit()
                    .putBoolean("activated", true)
                    .putString("backend", backend)
                    .putInt("shell_uid", uid!!.toInt())
                    .apply()
                // Do not restart the clock when the session is already being timed.
                if (!ShellUptime.snapshot(activationPrefs, currentBoot).running) {
                    ShellUptime.start(activationPrefs, currentBoot)
                }
                ShellPostActivation.runAsync(context)
                output += "\n\n" + context.getString(R.string.terminal_auto_check_adb_success)
            } else {
                output += "\n\n" + context.getString(R.string.terminal_auto_check_no_permission)
                output += "\n\n" + context.getString(R.string.terminal_android10_requires_external)
            }
        } else {
            output += context.getString(
                R.string.terminal_failed,
                result.exceptionOrNull()?.message.orEmpty(),
            )
            output += "\n\n" + context.getString(R.string.terminal_auto_check_no_permission)
            output += "\n\n" + context.getString(R.string.terminal_android10_requires_external)
        }
        running = false
        startupDone = true
    }

    fun executeConfirmed() {
        val input = pendingCommand.trim()
        if (input.isEmpty()) return
        if (!AllFilesAccess.isGranted(context)) {
            confirmVisible = false
            running = false
            output = "需要先授予“管理所有文件”权限，再执行终端命令。"
            return
        }
        confirmVisible = false
        if (!shellConnected) {
            output = context.getString(R.string.terminal_backend_missing)
            return
        }
        recordCommandHistory(input)
        scope.launch {
            stopRequested = false
            running = true
            val header = "$ $input\n"
            output = header
            val updates = Channel<String>(Channel.BUFFERED)
            val liveOutput = StringBuilder()
            val collector = launch {
                for (chunk in updates) {
                    liveOutput.append(chunk)
                    output = header + liveOutput.toString()
                }
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    AdbSessionManager.executeStreamingWithExit(input) { isStderr, chunk ->
                        val rendered = if (isStderr) context.getString(R.string.terminal_stderr_prefix) + chunk else chunk
                        updates.trySend(rendered)
                    }
                }
            }
            updates.close()
            collector.join()
            output = if (stopRequested) {
                buildString {
                    append(header)
                    append(liveOutput)
                    if (liveOutput.isNotEmpty()) append("\n")
                    append(context.getString(R.string.terminal_stopped))
                }
            } else if (result.isSuccess) {
                val execution = result.getOrThrow()
                buildString {
                    append(header)
                    append(liveOutput.toString().ifBlank { context.getString(R.string.terminal_no_output) })
                    append("\n")
                    when (execution.exitCode) {
                        null -> append(context.getString(R.string.terminal_exit_code_unavailable))
                        AdbClient.EXIT_STATUS_UNKNOWN -> append(context.getString(R.string.terminal_exit_code_unknown))
                        else -> append(context.getString(R.string.terminal_exit_code, execution.exitCode))
                    }
                }
            } else {
                buildString {
                    append(header)
                    append(liveOutput)
                    if (liveOutput.isNotEmpty()) append("\n")
                    append(context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty()))
                }
            }
            shellConnected = AdbSessionManager.isConnected()
            running = false
        }
    }

    val dangerousCommand = remember(pendingCommand) {
        listOf("rm -rf", "mkfs", "dd if=", "pm uninstall", "pm clear", "settings put", "setprop", "reboot", "poweroff", "wipe", "format", "fastboot")
            .any { pendingCommand.contains(it, ignoreCase = true) }
    }
    val backendLabel = when {
        shellConnected -> stringResource(R.string.terminal_backend_adb)
        runStartupCheck -> stringResource(R.string.terminal_backend_missing)
        else -> stringResource(R.string.terminal_backend_missing)
    }
    val commandEntryAllowed = (!runStartupCheck || startupDone) && shellConnected && allFilesGranted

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
            if (!runStartupCheck) {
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
                if (!shellConnected) {
                    Text(stringResource(R.string.terminal_backend_missing),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                AllFilesAccessCard(granted = allFilesGranted, onRequest = requestAllFiles)
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.terminal_input_hint)) },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !running && commandEntryAllowed,
                    trailingIcon = {
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!pasted.isNullOrEmpty()) command = pasted
                        }) { Text("粘贴") }
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    if (running) {
                        OutlinedButton(
                            onClick = {
                                stopRequested = true
                                // Closing just the stream keeps the verified session
                                // alive; dropping the socket is the fallback.
                                if (!AdbSessionManager.cancelActiveCommand()) {
                                    shellConnected = false
                                    val activationPrefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
                                    ShellUptime.stop(activationPrefs)
                                    activationPrefs.edit()
                                        .putBoolean("activated", false)
                                        .remove("backend")
                                        .remove("shell_uid")
                                        .apply()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.terminal_stop))
                        }
                    } else {
                        Button(
                            onClick = {
                                if (command.isBlank()) output = context.getString(R.string.terminal_empty)
                                else { pendingCommand = command.trim(); confirmVisible = true }
                            },
                            enabled = commandEntryAllowed,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.terminal_run))
                        }
                    }
                    OutlinedButton(onClick = { output = "" }, enabled = !running, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.terminal_clear))
                    }
                    Box {
                        IconButton(
                            onClick = { historyMenuExpanded = true },
                            enabled = !running,
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = stringResource(R.string.terminal_history))
                        }
                        DropdownMenu(
                            expanded = historyMenuExpanded,
                            onDismissRequest = { historyMenuExpanded = false },
                        ) {
                            if (commandHistory.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.terminal_history_empty)) },
                                    enabled = false,
                                    onClick = {},
                                )
                            } else {
                                commandHistory.forEach { entry ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                entry,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        },
                                        onClick = {
                                            command = entry
                                            historyMenuExpanded = false
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.terminal_history_clear)) },
                                    onClick = {
                                        commandHistory.clear()
                                        historyPrefs.edit().remove("command_history").apply()
                                        historyMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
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

private const val MAX_TERMINAL_OUTPUT_CHARS = 64_000
