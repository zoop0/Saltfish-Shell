package com.sukisu.nova.adb

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.sukisu.nova.R
import com.sukisu.nova.ui.MainActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Passive Shell permission requests.
 *
 * Saltfish Shell no longer scans every installed package. A package that needs
 * Shell access asks for permission itself through [ShellRequestProvider] (or is
 * explicitly selected by the user in the manual-add dialog). Requests stay at
 * the top of the Shell permissions page until the user allows or denies them.
 */
object ShellRequestStore {
    data class Request(
        val packageName: String,
        val requestedAt: Long,
        val source: String = SOURCE_PROVIDER,
    )

    const val SOURCE_PROVIDER = "provider"
    const val SOURCE_MANUAL = "manual"

    private const val PREFS = "saltfish_shell_requests"
    private const val KEY_PENDING = "pending_requests"
    private const val CHANNEL = "saltfish_shell_requests"
    private const val NOTIFICATION_ID = 812
    private val safePackage = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val flows = ConcurrentHashMap<String, MutableStateFlow<List<Request>>>()

    private fun flowFor(context: Context): MutableStateFlow<List<Request>> =
        flows.getOrPut(context.applicationContext.packageName) {
            MutableStateFlow(load(context))
        }

    fun pendingFlow(context: Context): StateFlow<List<Request>> = flowFor(context)

    fun pending(context: Context): List<Request> = flowFor(context).value

    fun pendingPackages(context: Context): Set<String> = pending(context).map { it.packageName }.toSet()

    private fun load(context: Context): List<Request> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PENDING, emptySet()).orEmpty()
        return raw.mapNotNull { entry ->
            val packageName = entry.substringBefore('|').trim()
            if (!safePackage.matches(packageName)) return@mapNotNull null
            val at = entry.substringAfter('|', "").toLongOrNull() ?: 0L
            val source = entry.substringAfterLast('|', SOURCE_PROVIDER).ifBlank { SOURCE_PROVIDER }
            Request(packageName, at, source)
        }.sortedBy { it.requestedAt }
    }

    private fun save(context: Context, requests: List<Request>) {
        val entries = requests.map { "${it.packageName}|${it.requestedAt}|${it.source}" }.toSet()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_PENDING, entries).apply()
        flowFor(context).value = requests
    }

    /**
     * Records a request. Returns true only when it was newly accepted; unknown,
     * malformed or self packages are rejected so the management list stays clean.
     */
    @Synchronized
    fun record(context: Context, packageName: String, source: String = SOURCE_PROVIDER): Boolean {
        val pkg = packageName.trim()
        if (!safePackage.matches(pkg)) return false
        if (pkg == context.packageName) return false
        val exists = runCatching {
            context.packageManager.getApplicationInfo(pkg, 0)
            true
        }.getOrDefault(false)
        if (!exists) return false
        val current = pending(context).toMutableList()
        if (current.any { it.packageName == pkg }) return false
        current.add(Request(pkg, System.currentTimeMillis(), source))
        save(context, current.sortedBy { it.requestedAt })
        notifyRequest(context, pkg, source)
        return true
    }

    @Synchronized
    fun remove(context: Context, packageName: String) {
        val current = pending(context)
        val filtered = current.filterNot { it.packageName == packageName }
        if (filtered.size != current.size) save(context, filtered)
    }

    @Synchronized
    fun clear(context: Context) {
        save(context, emptyList())
    }

    private fun notifyRequest(context: Context, packageName: String, source: String) {
        if (source == SOURCE_MANUAL) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL,
                        "Shell 权限申请",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "有应用主动申请 Shell 权限时提醒"
                        setShowBadge(true)
                    },
                )
            }
            val label = runCatching {
                val info = context.packageManager.getApplicationInfo(packageName, 0)
                context.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(packageName)
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_OPEN_SHELL_PERMISSIONS, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                packageName.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = android.app.Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_saltfish)
                .setContentTitle("应用申请 Shell 权限")
                .setContentText("$label（${packageName.substringAfterLast('.')}）正在申请 Shell 权限，点击查看")
                .setStyle(android.app.Notification.BigTextStyle().bigText("$label（$packageName）主动申请 Shell 权限，请前往「Shell 权限」页检查包名并决定是否授权。"))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID + (packageName.hashCode() and 0xff), notification)
        }
    }

    const val EXTRA_OPEN_SHELL_PERMISSIONS = "open_shell_permissions"
}

fun Context.shellPermissionRequestUri(): android.net.Uri =
    android.net.Uri.parse("content://$packageName.shellrequest")