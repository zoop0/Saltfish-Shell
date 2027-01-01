package com.sukisu.nova.ui.screen.scripts

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.TerminalCommandHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    onBack: () -> Unit,
    onOpenCommandStore: () -> Unit = {},
    runStartupCheck: Boolean = false,
    startupScript: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var command by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var stopRequested by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    var pendingCommand by rememberSaveable { mutableStateOf("") }
    var startupDone by rememberSaveable { mutableStateOf(!runStartupCheck) }
    var autoScriptDone by rememberSaveable { mutableStateOf(false) }
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var localProcess by remember { mutableStateOf<Process?>(null) }
    var writeSettingsGranted by remember { mutableStateOf(Settings.System.canWrite(context)) }

    // Keep the transcript tail bounded; unbounded text can crash on restore.
    LaunchedEffect(output) {
        if (output.length > MAX_TERMINAL_OUTPUT_CHARS) {
            output = output.takeLast(MAX_TERMINAL_OUTPUT_CHARS)
        }
    }

    val writeSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        writeSettingsGranted = Settings.System.canWrite(context)
        if (writeSettingsGranted && runStartupCheck && !startupDone && !AdbSessionManager.isConnected()) {
            runStartupDiagnostic(
                context, scope, diagnostic = "id -u && getprop ro.build.version.sdk && getprop ro.build.version.release",
                shellConnected = false,
                onOutput = { output = it }, onRunning = { running = it },
                onDone = { startupDone = true }, onActiveChange = { shellConnected = it },
            )
        }
    }

    fun requestWriteSettings() {
        runCatching {
            writeSettingsLauncher.launch(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
            )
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
        writeSettingsGranted = Settings.System.canWrite(context)
    }

    LaunchedEffect(runStartupCheck) {
        if (!runStartupCheck) return@LaunchedEffect
        runStartupDiagnostic(
            context, scope, diagnostic = "id -u && getprop ro.build.version.sdk && getprop ro.build.version.release",
            shellConnected = AdbSessionManager.isConnected(),
            onOutput = { output = it }, onRunning = { running = it },
            onDone = { startupDone = true }, onActiveChange = { shellConnected = it },
            writeSettingsGranted = writeSettingsGranted,
        )
    }

    // 咸鱼临时 Root：从插件页跳转过来后自动运行完整检测、文件校验与提权脚本。
    LaunchedEffect(startupScript, writeSettingsGranted, shellConnected) {
        if (startupScript.isNullOrBlank() || autoScriptDone || running) return@LaunchedEffect
        if (!writeSettingsGranted) {
            requestWriteSettings()
            return@LaunchedEffect
        }
        autoScriptDone = true
        running = true
        command = ""
        val header = "$ " + startupScript + "\n"
        output = header
        val updates = Channel<String>(Channel.UNLIMITED)
        val liveOutput = StringBuilder()
        val collector = launch {
            for (chunk in updates) {
                liveOutput.append(chunk)
                output = header + liveOutput.toString()
            }
        }
        val result = runCatching {
            withContext(Dispatchers.IO) {
                if (AdbSessionManager.isConnected()) {
                    val execution = AdbSessionManager.executeStreamingWithExit(startupScript) { isStderr, chunk ->
                        updates.trySend(if (isStderr) context.getString(R.string.terminal_stderr_prefix) + chunk else chunk)
                    }
                    execution.exitCode ?: 0
                } else {
                    val process = ProcessBuilder("/system/bin/sh", "-c", startupScript).redirectErrorStream(true).start()
                    process.inputStream.bufferedReader().use { reader ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            if (count > 0) updates.trySend(String(buffer, 0, count))
                        }
                    }
                    process.waitFor()
                }
            }
        }
        updates.close()
        collector.join()
        output = buildString {
            append(header)
            append(liveOutput)
            if (liveOutput.isNotEmpty()) append("\n")
            result.onSuccess { append(context.getString(R.string.terminal_exit_code, it)) }
                .onFailure { append(context.getString(R.string.terminal_failed, it.message.orEmpty())) }
        }
        shellConnected = AdbSessionManager.isConnected()
        running = false
    }

    fun executeConfirmed() {
        val input = pendingCommand.trim()
        if (input.isEmpty()) return
        confirmVisible = false
        if (!writeSettingsGranted) {
            output = "请先允许“修改系统设置”，再执行终端脚本。"
            return
        }
        recordCommandHistory(input)
        val useAdb = AdbSessionManager.isConnected()
        shellConnected = useAdb
        scope.launch {
            stopRequested = false
            running = true
            val header = "$ $input\n"
            output = header
            val updates = Channel<String>(Channel.UNLIMITED)
            val liveOutput = StringBuilder()
            val collector = launch {
                for (chunk in updates) {
                    liveOutput.append(chunk)
                    output = header + liveOutput.toString()
                }
            }
            if (useAdb) {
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
                        append(header); append(liveOutput)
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
                            AdbSessionManager.EXIT_STATUS_UNKNOWN -> append(context.getString(R.string.terminal_exit_code_unknown))
                            else -> append(context.getString(R.string.terminal_exit_code, execution.exitCode))
                        }
                    }
                } else {
                    buildString {
                        append(header); append(liveOutput)
                        if (liveOutput.isNotEmpty()) append("\n")
                        append(context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty()))
                    }
                }
                shellConnected = AdbSessionManager.isConnected()
            } else {
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        val process = ProcessBuilder("/system/bin/sh", "-c", input).start()
                        localProcess = process
                        val outThread = Thread { pumpStream(process.inputStream, "", updates) }.apply { start() }
                        val errThread = Thread {
                            pumpStream(process.errorStream, context.getString(R.string.terminal_stderr_prefix), updates)
                        }.apply { start() }
                        val code = process.waitFor()
                        runCatching { outThread.join(700) }
                        runCatching { errThread.join(700) }
                        localProcess = null
                        code
                    }
                }
                updates.close()
                collector.join()
                output = if (stopRequested) {
                    buildString {
                        append(header); append(liveOutput)
                        if (liveOutput.isNotEmpty()) append("\n")
                        append(context.getString(R.string.terminal_stopped))
                    }
                } else if (result.isSuccess) {
                    buildString {
                        append(header)
                        append(liveOutput.toString().ifBlank { context.getString(R.string.terminal_no_output) })
                        append("\n")
                        append(context.getString(R.string.terminal_exit_code, result.getOrDefault(0)))
                    }
                } else {
                    buildString {
                        append(header); append(liveOutput)
                        if (liveOutput.isNotEmpty()) append("\n")
                        append(context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty()))
                    }
                }
            }
            running = false
        }
    }

    val dangerousCommand = remember(pendingCommand) {
        listOf("rm -rf", "mkfs", "dd if=", "pm uninstall", "pm clear", "settings put", "setprop", "reboot", "poweroff", "wipe", "format", "fastboot")
            .any { pendingCommand.contains(it, ignoreCase = true) }
    }
    val backendLabel = if (shellConnected) {
        stringResource(R.string.terminal_backend_adb)
    } else {
        stringResource(R.string.terminal_backend_local)
    }
    val commandEntryAllowed = (!runStartupCheck || startupDone) && writeSettingsGranted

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
                actions = {
                    TextButton(onClick = onOpenCommandStore) {
                        Text("指令商店", fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        backendLabel,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            /* 终端调试唯一需要的特殊权限：允许修改系统设置 */
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = if (writeSettingsGranted) MaterialTheme.colorScheme.surfaceContainer
                else MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            if (writeSettingsGranted) "修改系统信息权限已允许" else "允许修改系统信息",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (writeSettingsGranted) {
                                "本地脚本终端可直接执行脚本，无需“管理所有文件”或 Shell 激活。"
                            } else {
                                "终端调试只需要这一个权限；无需管理所有文件，也无需先激活 Shell。"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (writeSettingsGranted) {
                        Text("已允许", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    } else {
                        Button(onClick = { requestWriteSettings() }) { Text("去允许") }
                    }
                }
            }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        stringResource(R.string.terminal_warning),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.terminal_input_hint)) },
                    minLines = 3,
                    maxLines = 6,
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
                                val local = localProcess
                                if (local != null) {
                                    runCatching { local.destroy() }
                                } else if (!AdbSessionManager.cancelActiveCommand()) {
                                    shellConnected = false
                                    val activationPrefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
                                    ShellUptime.reset(activationPrefs)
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
            Spacer(Modifier.height(2.dp))
        }
    }
}

private fun pumpStream(input: InputStream, prefix: String, updates: Channel<String>) {
    runCatching {
        input.bufferedReader().use { reader: BufferedReader ->
            val buffer = CharArray(1024)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (count > 0) {
                    val text = String(buffer, 0, count)
                    if (text.isNotEmpty()) updates.trySend(prefix + text)
                }
            }
        }
    }
}

private fun runStartupDiagnostic(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    diagnostic: String,
    shellConnected: Boolean,
    onOutput: (String) -> Unit,
    onRunning: (Boolean) -> Unit,
    onDone: () -> Unit,
    onActiveChange: (Boolean) -> Unit,
    writeSettingsGranted: Boolean = Settings.System.canWrite(context),
) {
    scope.launch {
        onRunning(true)
        var text = "$ $diagnostic\n"
        if (shellConnected) {
            val result = runCatching { withContext(Dispatchers.IO) { AdbSessionManager.execute(diagnostic) } }
            if (result.isSuccess) {
                val details = result.getOrNull().orEmpty()
                text += details.ifBlank { context.getString(R.string.terminal_no_output) }
                val uid = details.lineSequence().firstOrNull()?.trim()
                if (uid == "2000" && AdbSessionManager.isConnected()) {
                    val currentBoot = runCatching {
                        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                    }.getOrDefault(-1)
                    val prefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
                    prefs.edit()
                        .putBoolean("activated", true)
                        .putString("backend", "adb_shell")
                        .putInt("shell_uid", 2000)
                        .apply()
                    if (!ShellUptime.snapshot(prefs, currentBoot).running) ShellUptime.start(prefs, currentBoot)
                    text += "\n\n" + context.getString(R.string.terminal_auto_check_adb_success)
                } else {
                    text += "\n\n" + context.getString(R.string.terminal_local_ready, uid.orEmpty().ifBlank { "?" })
                }
            } else {
                text += context.getString(R.string.terminal_failed, result.exceptionOrNull()?.message.orEmpty())
            }
        } else if (writeSettingsGranted) {
            val uid = runCatching {
                withContext(Dispatchers.IO) {
                    val p = ProcessBuilder("/system/bin/sh", "-c", diagnostic).redirectErrorStream(true).start()
                    val out = p.inputStream.bufferedReader().readText().trim()
                    p.waitFor()
                    out
                }
            }.getOrNull().orEmpty()
            text += uid.ifBlank { context.getString(R.string.terminal_no_output) }
            val firstUid = uid.lineSequence().firstOrNull()?.trim().orEmpty()
            text += "\n\n" + context.getString(R.string.terminal_local_ready, firstUid.ifBlank { "?" })
            onActiveChange(AdbSessionManager.isConnected())
        } else {
            text += "请先点击上方“去允许”，授予“允许修改系统设置”权限后即可直接运行本地脚本终端。"
        }
        onOutput(text)
        onRunning(false)
        onDone()
    }
}

private const val MAX_TERMINAL_OUTPUT_CHARS = 64_000
