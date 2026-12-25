package com.sukisu.nova.ui.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.AdbSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * "All files access" required before the terminal or memory cleanup runs.
 *
 * Android 11+ uses the system MANAGE_EXTERNAL_STORAGE app-op / settings page.
 * Android 10 (the app's minimum baseline) uses the legacy WRITE_EXTERNAL_STORAGE
 * runtime permission together with requestLegacyExternalStorage in the manifest.
 * A verified Shell (UID 2000) can grant the app-op directly through appops/pm.
 */
object AllFilesAccess {
    fun isGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }

    fun openSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // Android 10 runtime permission is requested by the caller's launcher;
            // app details is the fallback when it was permanently denied.
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        val appSpecific = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launched = runCatching {
            if (appSpecific.resolveActivity(context.packageManager) != null) {
                context.startActivity(appSpecific)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!launched) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    /** Tries to grant the required access through the verified ADB Shell session. */
    suspend fun tryGrantViaShell(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!AdbSessionManager.isConnected()) return@withContext isGranted(context)
        val pkg = context.packageName
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                AdbSessionManager.execute("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
            } else {
                AdbSessionManager.execute("pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
            }
        }
        isGranted(context)
    }
}

/** Polls the permission so returning from the system settings page updates the UI. */
@Composable
fun rememberAllFilesAccessGranted(): Boolean {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(AllFilesAccess.isGranted(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = AllFilesAccess.isGranted(context)
    }
    LaunchedEffect(context) {
        while (true) {
            val now = AllFilesAccess.isGranted(context)
            if (now != granted) granted = now
            delay(1_000L)
        }
    }
    return granted
}

/** Returns a click handler that opens the correct system permission flow for the SDK level. */
@Composable
fun rememberAllFilesAccessRequester(): () -> Unit {
    val context = LocalContext.current
    val legacyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    return remember(context) {
        {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                legacyLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                AllFilesAccess.openSettings(context)
            }
        }
    }
}

/** Shared permission card shown by Terminal and Memory Cleanup before their actions run. */
@Composable
fun AllFilesAccessCard(
    granted: Boolean,
    onRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (granted) return
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "需要“管理所有文件”权限",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                "使用终端或内存清理前，请授予管理所有文件权限；已建立 Shell 会话时会尝试通过 ADB Shell 自动授予。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onRequest) {
                Text("授予管理所有文件权限")
            }
        }
    }
}
