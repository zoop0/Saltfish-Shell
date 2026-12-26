package com.sukisu.nova.ui.util

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adb.AdbSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Special app accesses needed by the activated Shell tools:
 *  - "管理所有文件" (MANAGE_EXTERNAL_STORAGE) for terminal/storage cleanup,
 *  - "检测所有应用" (usage access) for foreground-app detection such as live FPS.
 * Both can be granted directly through the verified UID 2000 Shell session.
 */
object SpecialAccess {
    fun isUsageAccessGranted(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun openUsageAccessSettings(context: Context) {
        val direct = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching {
            if (direct.resolveActivity(context.packageManager) != null) {
                context.startActivity(direct)
                true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    /** Attempts to grant both special accesses through the live ADB Shell session. */
    suspend fun grantAllViaShell(context: Context): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        if (!AdbSessionManager.isConnected()) {
            return@withContext AllFilesAccess.isGranted(context) to isUsageAccessGranted(context)
        }
        val pkg = context.packageName
        runCatching {
            AdbSessionManager.execute("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
        }
        runCatching {
            AdbSessionManager.execute("appops set $pkg GET_USAGE_STATS allow")
        }
        delay(300L)
        AllFilesAccess.isGranted(context) to isUsageAccessGranted(context)
    }
}

@Composable
fun SpecialAccessCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allFiles by remember { mutableStateOf(AllFilesAccess.isGranted(context)) }
    var usage by remember { mutableStateOf(SpecialAccess.isUsageAccessGranted(context)) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        allFiles = AllFilesAccess.isGranted(context)
        usage = SpecialAccess.isUsageAccessGranted(context)
    }

    LaunchedEffect(Unit) {
        if (!allFiles || !usage) {
            SpecialAccess.grantAllViaShell(context)
            refresh()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "特殊权限授予",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "激活 Shell 后可在这里授予管理所有文件与检测所有应用的访问权限；已连接时会先尝试通过 ADB Shell 自动授予。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AccessRow(
                title = "管理所有文件",
                description = if (allFiles) "已授予，可管理设备文件" else "未授予，点击进入系统授权页",
                granted = allFiles,
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = SpecialAccess.grantAllViaShell(context)
                        allFiles = result.first
                        usage = result.second
                        if (!allFiles) {
                            runCatching { AllFilesAccess.openSettings(context) }
                        } else {
                            Toast.makeText(context, "已授予管理所有文件权限", Toast.LENGTH_SHORT).show()
                        }
                        busy = false
                    }
                },
            )
            AccessRow(
                title = "检测所有应用（使用情况访问）",
                description = if (usage) "已授予，可检测前台应用" else "未授予，点击进入系统授权页",
                granted = usage,
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = SpecialAccess.grantAllViaShell(context)
                        allFiles = result.first
                        usage = result.second
                        if (!usage) {
                            SpecialAccess.openUsageAccessSettings(context)
                        } else {
                            Toast.makeText(context, "已授予检测所有应用权限", Toast.LENGTH_SHORT).show()
                        }
                        busy = false
                    }
                },
            )
        }
    }
}

@Composable
private fun AccessRow(
    title: String,
    description: String,
    granted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                description,
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Text(
                "已授予",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
        } else {
            Button(onClick = onClick, enabled = enabled) { Text("去授予") }
        }
    }
}