package com.sukisu.nova.adb

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import java.net.InetAddress
import java.util.concurrent.Executor

/**
 * Android 13+ NsdManager.ServiceInfoCallback path, isolated in its own class so
 * older systems (Android 10–12 / HarmonyOS based on Android 11–12) never load
 * API-33-only types while class-verifying AdbMdns.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AdbMdnsApi33(
    private val nsdManager: NsdManager,
) {
    interface Listener {
        fun onServiceUpdated(info: NsdServiceInfo, hosts: List<InetAddress>)
        fun onServiceLost(name: String)
        fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int)
        fun onUnregistered(name: String)
    }

    private val executor: Executor = Executor { it.run() }
    private val callbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

    fun register(info: NsdServiceInfo, listener: Listener) {
        val name = info.serviceName ?: return
        if (callbacks.containsKey(name)) return
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                val hosts = runCatching {
                    val method = serviceInfo.javaClass.getMethod("getHostAddresses")
                    @Suppress("UNCHECKED_CAST")
                    (method.invoke(serviceInfo) as? List<InetAddress>).orEmpty()
                }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(serviceInfo.host) }
                listener.onServiceUpdated(serviceInfo, hosts)
            }

            override fun onServiceLost() {
                listener.onServiceLost(name)
            }

            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                callbacks.remove(name)
                listener.onRegistrationFailed(info, errorCode)
            }

            override fun onServiceInfoCallbackUnregistered() {
                listener.onUnregistered(name)
            }
        }
        try {
            nsdManager.registerServiceInfoCallback(info, executor, callback)
            callbacks[name] = callback
        } catch (error: Throwable) {
            listener.onRegistrationFailed(info, -1)
        }
    }

    fun unregisterAll() {
        if (callbacks.isEmpty()) return
        val all = callbacks.values.toList()
        callbacks.clear()
        all.forEach { callback -> runCatching { nsdManager.unregisterServiceInfoCallback(callback) } }
    }

    companion object {
        fun isSupported(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            return runCatching {
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7
            }.getOrDefault(false)
        }
    }
}