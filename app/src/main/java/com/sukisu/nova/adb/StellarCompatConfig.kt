package com.sukisu.nova.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stellar 兼容配置桥。
 *
 * 内嵌的 Stellar 服务端（roro.stellar.server.StellarService）启动时会通过
 * ContentProvider.call("loadConfig") 读取管理器配置；这里把 Saltfish 授权页
 * 的 询问 / 允许 / 拒绝 决定转换成 StellarConfig JSON：
 *   0 = FLAG_ASK, 1 = FLAG_GRANTED, 2 = FLAG_DENIED
 * 服务端随后负责把真实的 Stellar / Shizuku Binder 推给对应应用。
 */
object StellarCompatConfig {
    private const val PREFS = "stellar_compat_provider"
    private const val KEY_CONFIG = "config_json"
    private const val SHIZUKU_MANAGER_PERMISSION = "moe.shizuku.manager.permission.MANAGER"

    private const val FLAG_ASK = 0
    private const val FLAG_GRANTED = 1
    private const val FLAG_DENIED = 2

    private fun metaString(info: android.content.pm.ApplicationInfo?, key: String): String {
        val meta = info?.metaData ?: return ""
        return runCatching { meta.get(key)?.toString().orEmpty() }.getOrDefault("")
    }

    private fun hasProvider(pkg: PackageInfo, suffix: String): Boolean {
        val expected = "${pkg.packageName}$suffix"
        return pkg.providers?.any { provider ->
            provider.authority?.split(';')?.any { it.trim() == expected } == true
        } == true
    }

    private fun isStellarCandidate(pkg: PackageInfo): Boolean {
        val raw = metaString(pkg.applicationInfo, "roro.stellar.permissions")
        if (raw.split(',').map { it.trim() }.any { it == "stellar" || it == "follow_stellar_startup" }) return true
        return hasProvider(pkg, ".stellar")
    }

    private fun isShizukuCandidate(pkg: PackageInfo): Boolean {
        return metaString(pkg.applicationInfo, "moe.shizuku.client.V3_SUPPORT")
            .equals("true", ignoreCase = true) || hasProvider(pkg, ".shizuku")
    }

    /**
     * Rebuild the full Stellar config from Saltfish's current decisions.
     * Every app that declares Shizuku / Stellar compatibility is included so
     * the embedded server can push its binder without needing a separate list.
     */
    fun buildConfigJson(context: Context): String {
        val allowed = ShellPermissionManager.approvedPackages(context) +
            ShellPermissionManager.authorizedPackages(context)
        val denied = ShellPermissionManager.deniedPackages(context)
        val pm = context.packageManager
        val flags = PackageManager.GET_META_DATA or PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS
        val installed = runCatching { pm.getInstalledPackages(flags) }.getOrElse { emptyList() }

        val packagesByUid = LinkedHashMap<Int, MutableList<String>>()
        val uidsWithAllowed = mutableSetOf<Int>()
        val uidsWithDenied = mutableSetOf<Int>()

        for (pkg in installed) {
            val info = pkg.applicationInfo ?: continue
            val packageName = pkg.packageName ?: continue
            if (packageName == context.packageName) continue
            if (packageName == "moe.shizuku.privileged.api") continue
            if (pkg.requestedPermissions?.contains(SHIZUKU_MANAGER_PERMISSION) == true) continue
            val isCandidate = isStellarCandidate(pkg) || isShizukuCandidate(pkg)
            if (!isCandidate && packageName !in allowed && packageName !in denied) continue
            val uid = info.uid
            packagesByUid.getOrPut(uid) { mutableListOf() }.add(packageName)
            if (packageName in allowed) uidsWithAllowed.add(uid)
            if (packageName in denied) uidsWithDenied.add(uid)
        }

        val packagesJson = JSONObject()
        for ((uid, names) in packagesByUid) {
            val flag = when {
                uid in uidsWithAllowed -> FLAG_GRANTED
                uid in uidsWithDenied -> FLAG_DENIED
                else -> FLAG_ASK
            }
            val permissions = JSONObject()
                .put("stellar", flag)
                .put("shizuku", flag)
            val entry = JSONObject()
                .put("packages", JSONArray(names))
                .put("permissions", permissions)
            packagesJson.put(uid.toString(), entry)
        }

        val root = JSONObject()
            .put("version", 1)
            .put("packages", packagesJson)
            .put("shizukuCompatEnabled", true)
            .put("accessibilityAutoStart", false)
            .put("daemonEnabled", false)

        val json = root.toString()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG, json).apply()
        return json
    }

    fun loadConfigJson(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CONFIG, null) ?: buildConfigJson(context)

    /**
     * Merge server-side permission changes (dialog allow/deny, auto requests)
     * back into Saltfish's decision store so the UI and next loadConfig agree.
     * StellarConfig stores internal flags: 0 ask, 1 granted, 2 denied.
     */
    fun applyServerConfig(context: Context, configJson: String) {
        val root = runCatching { JSONObject(configJson) }.getOrNull() ?: return
        val packages = root.optJSONObject("packages") ?: return
        val changed = LinkedHashMap<String, Int>()
        val keys = packages.keys()
        while (keys.hasNext()) {
            val uidKey = keys.next()
            val entry = packages.optJSONObject(uidKey) ?: continue
            val permissions = entry.optJSONObject("permissions")
            val flags = listOfNotNull(
                permissions?.takeIf { it.has("stellar") }?.optInt("stellar", 0),
                permissions?.takeIf { it.has("shizuku") }?.optInt("shizuku", 0),
            ).map { it.coerceIn(0, 2) }
            val flag = when {
                flags.any { it == 1 } -> 1
                flags.any { it == 2 } -> 2
                else -> 0
            }
            val names = entry.optJSONArray("packages") ?: continue
            for (i in 0 until names.length()) {
                val pkg = names.optString(i).trim()
                if (pkg.isNotEmpty() && pkg != context.packageName) changed[pkg] = flag
            }
        }
        for ((pkg, flag) in changed) {
            if (ShellPermissionManager.decisionFor(context, pkg) != flag) {
                ShellPermissionManager.setDecision(context, pkg, flag)
            }
        }
    }
}

/** Authority = `${applicationId}.stellar`，供内嵌 Stellar 服务端读取配置与回传 Binder。 */
class StellarCompatProvider : ContentProvider() {
    private companion object {
        const val EXTRA_BINDER = "roro.stellar.manager.intent.extra.BINDER"
    }

    override fun onCreate(): Boolean = true

    private fun readBinderContainer(extras: Bundle?): com.stellar.api.BinderContainer? {
        if (extras == null) return null
        extras.classLoader = com.stellar.api.BinderContainer::class.java.classLoader
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(EXTRA_BINDER, com.stellar.api.BinderContainer::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable(EXTRA_BINDER)
            }
        }.getOrNull()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        return when (method) {
            "loadConfig" -> Bundle().apply {
                val json = runCatching { StellarCompatConfig.buildConfigJson(ctx) }
                    .getOrElse { runCatching { StellarCompatConfig.loadConfigJson(ctx) }.getOrDefault("{}") }
                putString("configJson", json)
            }
            "saveConfig" -> {
                extras?.getString("configJson")?.let { json ->
                    runCatching { StellarCompatConfig.applyServerConfig(ctx, json) }
                }
                Bundle()
            }
            "sendBinder" -> {
                StellarManagerBridge.onBinderReceived(extras)
                Bundle().apply { putBoolean("ok", true) }
            }
            "getBinder" -> {
                // Same contract as Stellar's manager provider: return the real
                // IStellarService binder only while it is alive. This lets a
                // Stellar client recover after service/app restart without
                // relying solely on a foreground broadcast.
                val container = StellarManagerBridge.currentBinderContainer() ?: return null
                Bundle().apply { putParcelable(EXTRA_BINDER, container) }
            }
            "sendUserService" -> {
                val container = readBinderContainer(extras)
                if (container?.binder == null || !StellarManagerBridge.attachUserService(container.binder, extras)) {
                    return null
                }
                Bundle().apply {
                    StellarManagerBridge.currentBinderContainer()?.let { putParcelable(EXTRA_BINDER, it) }
                }
            }
            "clearLogs" -> Bundle()
            "saveLog" -> Bundle()
            else -> Bundle()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
