package com.sukisu.nova.adb

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receives the embedded Stellar server's permission request and shows the
 * confirmation dialog:
 *
 *      [app icon]
 *      [app name]
 *   该应用正在获取 shell 权限，是否放行？
 *        放行        拒绝
 *
 * The decision is persisted to ShellPermissionManager and sent back through the
 * real IStellarService Binder. After 放行 a bottom snackbar shows 已授予权限.
 */
class StellarPermissionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra("uid", -1)
        val pid = intent.getIntExtra("pid", -1)
        val requestCode = intent.getIntExtra("requestCode", -1)
        val permission = intent.getStringExtra("permission") ?: "stellar"
        val appInfo: ApplicationInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("applicationInfo", ApplicationInfo::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("applicationInfo")
            }
        }.getOrNull()
        val resolvedInfo = appInfo ?: runCatching {
            val pkg = packageManager.getPackagesForUid(uid)?.firstOrNull() ?: return@runCatching null
            packageManager.getApplicationInfo(pkg, 0)
        }.getOrNull()
        val packageName = resolvedInfo?.packageName
            ?: runCatching { packageManager.getPackagesForUid(uid)?.firstOrNull() }.getOrNull().orEmpty()
        val label = runCatching {
            resolvedInfo?.let { packageManager.getApplicationLabel(it).toString() }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName.ifBlank { "未知应用" }

        setContent {
            PermissionDialogContent(
                uid = uid,
                pid = pid,
                requestCode = requestCode,
                permission = permission,
                packageName = packageName,
                label = label,
                appInfo = resolvedInfo,
                onFinish = { finish() },
            )
        }
    }
}

@Composable
private fun PermissionDialogContent(
    uid: Int,
    pid: Int,
    requestCode: Int,
    permission: String,
    packageName: String,
    label: String,
    appInfo: ApplicationInfo?,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    var lastAction by remember { mutableStateOf<String?>(null) }
    val icon = remember(packageName, appInfo) {
        val drawable = runCatching {
            appInfo?.let { context.packageManager.getApplicationIcon(it) }
        }.getOrNull()
        runCatching { drawable?.toBitmap(144, 144)?.asImageBitmap() }.getOrNull()
    }

    fun submit(allowed: Boolean) {
        if (busy) return
        busy = true
        lastAction = if (allowed) "allow" else "deny"
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                if (packageName.isNotBlank()) {
                    runCatching {
                        ShellPermissionManager.setDecision(
                            context.applicationContext,
                            packageName,
                            if (allowed) 1 else 2,
                        )
                    }
                }
                var dispatched = StellarManagerBridge.dispatchPermissionResult(
                    uid = uid,
                    pid = pid,
                    requestCode = requestCode,
                    allowed = allowed,
                    onetime = false,
                    permission = permission,
                )
                if (!dispatched) {
                    // 主应用进程被系统回收后重建时，服务端 Binder 尚未送达；
                    // 重启内嵌服务重发 Binder，并把权限标记同步进新服务配置。
                    runCatching { StellarCompatService.syncAndRestart(context.applicationContext) }
                    StellarManagerBridge.awaitService(5000L)
                    dispatched = StellarManagerBridge.dispatchPermissionResult(
                        uid = uid,
                        pid = pid,
                        requestCode = requestCode,
                        allowed = allowed,
                        onetime = false,
                        permission = permission,
                    )
                }
                dispatched
            }
            if (!ok) {
                busy = false
                snackbarHostState.showSnackbar("授权失败：内嵌 Stellar 服务未响应", duration = SnackbarDuration.Long)
                return@launch
            }
            val msg = if (allowed) "已授予权限" else "已拒绝"
            launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            }
            delay(if (allowed) 1100L else 650L)
            onFinish()
        }
    }

    Box(modifier = Modifier.fillMaxSize().imePadding()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.46f)),
        )
        Card(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 26.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = label,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(18.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                    )
                }
                Text(
                    text = label,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
                if (packageName.isNotBlank()) {
                    Text(
                        text = packageName,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "该应用正在获取 shell 权限，是否放行？",
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { submit(false) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("拒绝", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { submit(true) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (busy && lastAction == "allow") "放行中…" else "放行",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 34.dp),
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = RoundedCornerShape(50),
                containerColor = Color(0xFF1F2937),
                contentColor = Color.White,
            )
        }
    }
}
