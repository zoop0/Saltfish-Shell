package com.sukisu.nova.adb

import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap

/** 接收内嵌 Stellar 服务端的权限请求广播并展示授权确认。 */
class StellarPermissionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra("uid", -1)
        val pid = intent.getIntExtra("pid", -1)
        val requestCode = intent.getIntExtra("requestCode", -1)
        val denyOnce = intent.getBooleanExtra("denyOnce", true)
        val permission = intent.getStringExtra("permission") ?: "stellar"
        @Suppress("DEPRECATION")
        val appInfo: ApplicationInfo? = intent.getParcelableExtra("applicationInfo")
        val packageName = appInfo?.packageName
            ?: runCatching { packageManager.getPackagesForUid(uid)?.firstOrNull() }.getOrNull().orEmpty()
        val label = runCatching {
            appInfo?.let { packageManager.getApplicationLabel(it).toString() }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName.ifBlank { "未知应用" }

        fun finishWith(allowed: Boolean, onetime: Boolean) {
            if (!onetime && packageName.isNotBlank()) {
                ShellPermissionManager.setDecision(this, packageName, if (allowed) 1 else 2)
            }
            StellarManagerBridge.dispatchPermissionResult(uid, pid, requestCode, allowed, onetime, permission)
            finish()
        }

        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            val icon = remember {
                                runCatching { packageManager.getApplicationIcon(appInfo!!) }.getOrNull()
                                    ?.let { runCatching { it.toBitmap(96, 96).asImageBitmap() }.getOrNull() }
                            }
                            if (icon != null) {
                                Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(52.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text(
                            if (permission == "stellar") "请求使用 Stellar Shell 权限" else "请求使用 Shizuku 权限",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "允许后该应用可通过 Saltfish 内嵌的 Stellar 服务执行授权范围内的 Shell 操作。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { finishWith(true, false) }, modifier = Modifier.fillMaxWidth()) {
                            Text("允许")
                        }
                        if (denyOnce) {
                            OutlinedButton(onClick = { finishWith(true, true) }, modifier = Modifier.fillMaxWidth()) {
                                Text("仅本次允许")
                            }
                        }
                        OutlinedButton(onClick = { finishWith(false, false) }, modifier = Modifier.fillMaxWidth()) {
                            Text("拒绝")
                        }
                    }
                }
            }
        }
    }
}
