package com.sukisu.nova

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.system.Os
import android.util.Log
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.sukisu.nova.ai.api.AiFeatureBridge
import com.sukisu.nova.ai.host.ManagerAiHost
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ui.util.BuiltinAppIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        if (AiFeatureBridge.isAvailable) AiFeatureBridge.install(ManagerAiHost(this))

        if (!isUserUnlocked()) return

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
}
