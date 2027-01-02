package com.sukisu.nova

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.UserManager
import android.system.Os
import android.util.Log
import androidx.lifecycle.ViewModelStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelStoreOwner
import com.sukisu.nova.ai.api.AiFeatureBridge
import com.sukisu.nova.ai.host.ManagerAiHost
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.RootAccess
import com.sukisu.nova.adb.ShizukuShell
import com.sukisu.nova.adb.StellarCompatService
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.adbplugin.AdbPluginManager
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ui.util.BuiltinAppIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sukisu.nova.BuildConfig
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

/**
 * Application services shared by the Android UI.
 *
 * Root/SU manager initialization has deliberately been removed. Saltfish Shell
 * must run as a normal app and obtain shell access only through its own ADB
 * pairing and transport implementation.
 */
lateinit var ksuApp: KernelSUApplication

class KernelSUApplication : Application(), ViewModelStoreOwner {

    companion object {
        private const val TAG = "SaltfishApplication"
        private const val LAUNCHER_RESTORE_DELAY_MS = 1_500L
    }

    lateinit var okhttpClient: OkHttpClient
    private val appViewModelStore by lazy { ViewModelStore() }
    private val launcherRestoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var startedActivities = 0

    val isAppInForeground: Boolean
        get() = startedActivities > 0

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(com.sukisu.nova.ui.util.LocaleHelper.wrap(base))
    }

    private fun isUserUnlocked(): Boolean =
        getSystemService(UserManager::class.java)?.isUserUnlocked == true

    override fun onCreate() {
        super.onCreate()
        ksuApp = this
        AdbPluginManager.init(this)
        if (AiFeatureBridge.isAvailable) AiFeatureBridge.install(ManagerAiHost(this))

        if (!isUserUnlocked()) return
        launcherRestoreScope.launch { restoreSessionIfNeeded() }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities--
                if (startedActivities > 0 || activity.isChangingConfigurations) return
                launcherRestoreScope.launch {
                    delay(LAUNCHER_RESTORE_DELAY_MS.milliseconds)
                    if (startedActivities > 0) return@launch
                    runCatching {
                        val settings = SettingsRepositoryImpl()
                        BuiltinAppIcons.applyIfNeeded(
                            context = this@KernelSUApplication,
                            icon = BuiltinAppIcons.find(settings.appIconId),
                            dynamicColor = settings.appIconDynamicColor,
                        )
                    }.onFailure {
                        Log.w(TAG, "Cannot restore the launcher icon", it)
                    }
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        File(dataDir, "webroot").apply { if (!exists()) mkdirs() }
        Os.setenv("TMPDIR", cacheDir.absolutePath, true)

        okhttpClient = OkHttpClient.Builder()
            .cache(Cache(File(cacheDir, "okhttp"), 10 * 1024 * 1024))
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", "Saltfish-Shell/${BuildConfig.VERSION_CODE}")
                        .header("Accept-Language", Locale.getDefault().toLanguageTag())
                        .build()
                )
            }
            .build()
    }

    override val viewModelStore: ViewModelStore
        get() = appViewModelStore

    /**
     * 应用进程重启后，ADB 连接仍保存在已激活的咸鱼 ADB 插件进程内。
     * 这里重新绑定插件并执行真实的 `id` 校验（uid=2000），验证成功后恢复 Shell 会话与前台保活通知；
     * 若插件进程已不存在或连接失效，则清除会话，让界面如实显示未激活。
     */
    private suspend fun restoreSessionIfNeeded() = withContext(Dispatchers.IO) {
        val prefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean("activated", false)) return@withContext
        val savedBoot = prefs.getInt("activation_boot_count", -1)
        val currentBoot = runCatching {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        if (savedBoot >= 0 && currentBoot >= 0 && savedBoot != currentBoot) return@withContext
        val backend = prefs.getString("backend", "adb_shell")
        if (backend == "root" || backend == "jailbreak") {
            val viaPlugin = prefs.getBoolean("root_via_plugin", false)
            if (viaPlugin) {
                val probe = runCatching { AdbPluginManager.executeRootBlocking("id -u", 8000L) }.getOrNull()
                val uid = probe?.json?.optString("stdout").orEmpty().trim()
                if (probe?.ok == true && uid == "0") {
                    AdbSessionManager.installRoot(backend == "root", viaPlugin = true)
                    prefs.edit()
                        .putString("transport", "root")
                        .putInt("shell_uid", 0)
                        .apply()
                    StellarCompatService.ensureRunningAsync(this@KernelSUApplication)
                    return@withContext
                }
                Log.w(TAG, "Plugin root session restore rejected: code=${probe?.code} out=$uid")
                AdbSessionManager.close()
                prefs.edit()
                    .putBoolean("activated", false)
                    .putBoolean("root_via_plugin", false)
                    .putString("backend", "adb_shell")
                    .putInt("shell_uid", -1)
                    .apply()
                return@withContext
            }
            val probe = runCatching { RootAccess.probe(force = true) }.getOrNull()
            if (probe?.available == true) {
                AdbSessionManager.installRoot(probe.permanent)
                prefs.edit()
                    .putString("backend", if (probe.permanent) "root" else "jailbreak")
                    .putString("transport", "root")
                    .putInt("shell_uid", 0)
                    .apply()
                StellarCompatService.ensureRunningAsync(this@KernelSUApplication)
            } else {
                AdbSessionManager.close()
                prefs.edit()
                    .putBoolean("activated", false)
                    .putString("backend", "adb_shell")
                    .putInt("shell_uid", -1)
                    .apply()
            }
            return@withContext
        }
        if (backend == "adb_shell" && prefs.getString("transport", "") == "shizuku") {
            if (ShizukuShell.checkPermission() && ShizukuShell.pingBinder()) {
                val uid = runCatching { ShizukuShell.exec("id -u").trim().toIntOrNull() }.getOrNull()
                if (uid == 2000 || uid == 0) {
                    AdbSessionManager.installShizukuSession()
                    prefs.edit().putInt("shell_uid", uid).apply()
                    StellarCompatService.ensureRunningAsync(this@KernelSUApplication)
                    return@withContext
                }
            }
            AdbSessionManager.close()
            prefs.edit()
                .putBoolean("activated", false)
                .putString("backend", "adb_shell")
                .putInt("shell_uid", -1)
                .apply()
            return@withContext
        }
        restorePluginSessionIfNeeded()
    }

    private suspend fun restorePluginSessionIfNeeded() {
        val prefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean("activated", false)) return
        if (prefs.getString("backend", "") != "adb_shell") return
        val savedBoot = prefs.getInt("activation_boot_count", -1)
        val currentBoot = runCatching {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        if (savedBoot >= 0 && currentBoot >= 0 && savedBoot != currentBoot) return
        if (AdbPluginManager.quickCompatibilityError() != 0) return
        if (!AdbPluginManager.ensureBoundSync(9000L)) return
        // 先向插件做真实 UID 2000 校验，校验通过前绝不把 AdbSessionManager 标成已连接，
        // 否则冷启动瞬间首页会把“尚未激活/断开”误显示成“工作中”。
        val probe = AdbPluginManager.executeBlocking("id", 9000L)
        val uid = Regex("uid=(\\d+)").find(probe.json?.optString("stdout").orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        if (!probe.ok || uid != 2000) {
            Log.w(TAG, "Plugin session restore rejected: code=${probe.code}, uid=$uid")
            AdbSessionManager.close()
            return
        }
        AdbSessionManager.installPluginSession()
        StellarCompatService.ensureRunningAsync(this@KernelSUApplication)
    }
}
