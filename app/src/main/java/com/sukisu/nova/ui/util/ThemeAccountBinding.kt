package com.sukisu.nova.ui.util

import android.content.Context
import com.sukisu.nova.data.repository.AccountRepository
import java.io.File

/**
 * 把主题商店当前账户与已应用主题绑定：换账号/退出再登录时按账户恢复对应主题与背景。
 * 账户标识优先使用主题商店 AccountSession 的 user.id，其次 username，最后退化为 local。
 */
object ThemeAccountBinding {
    private const val PREFS = "theme_account_binding"
    private const val KEY_PENDING = "__pending_store_theme_key__"

    @Volatile
    var pendingStoreThemeKey: String? = null
        private set

    fun setPendingStoreThemeKey(key: String?) {
        pendingStoreThemeKey = key
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keyHash(accountKey: String): String = Integer.toHexString(accountKey.hashCode())

    fun activeAccountKey(context: Context): String? {
        val sessions = runCatching { AccountRepository(context).sessions.value }.getOrNull().orEmpty()
        val session = sessions.values.firstOrNull { it.token.isNotBlank() } ?: return null
        val base = session.baseUrl.trim().trimEnd('/')
        val uid = session.user.id.takeIf { it.isNotBlank() }
            ?: session.user.username.takeIf { it.isNotBlank() }
            ?: session.user.email.takeIf { !it.isNullOrBlank() }
            ?: "anonymous"
        return (if (base.isBlank()) "default" else base) + "|" + uid
    }

    fun backupFile(context: Context, accountKey: String): File =
        File(File(context.applicationContext.filesDir, "theme_account_backups").apply { mkdirs() },
            "theme_${keyHash(accountKey)}.sukisu")

    fun bindingThemeKey(context: Context, accountKey: String): String? =
        prefs(context).getString("theme_${keyHash(accountKey)}", null)

    fun bindingBackupPath(context: Context, accountKey: String): String? =
        prefs(context).getString("backup_${keyHash(accountKey)}", null)

    fun isPreferredTheme(context: Context, themeKey: String): Boolean {
        val account = activeAccountKey(context) ?: return false
        return bindingThemeKey(context, account) == themeKey
    }

    fun recordApplied(context: Context, themeKey: String, exportedBackup: File?) {
        val account = activeAccountKey(context) ?: return
        val p = prefs(context).edit()
        p.putString("theme_${keyHash(account)}", themeKey)
        if (exportedBackup != null && exportedBackup.isFile) {
            val dest = backupFile(context, account)
            runCatching {
                exportedBackup.copyTo(dest, overwrite = true)
                p.putString("backup_${keyHash(account)}", dest.absolutePath)
            }
        }
        p.apply()
    }
}
