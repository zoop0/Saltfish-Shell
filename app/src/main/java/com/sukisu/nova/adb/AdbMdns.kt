/* Adapted from RikkaApps/Shizuku and aShell You (Apache-2.0); see LICENSE and upstream source attribution. */
package com.sukisu.nova.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.wifi.WifiManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Local ADB mDNS discovery.
 *
 * Android 10–13 only permits one outstanding NsdManager.resolveService()
 * request per process. Pairing and connect discovery run together (as in
 * aShell You / Shizuku), so every resolve request is serialized through one
 * process-wide queue, failed resolves are retried, and known services are
 * re-resolved periodically. Adbd advertises this very device; the TLS
 * endpoint is reached through 127.0.0.1, matching Shizuku.
 */
@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val observer: Observer<ServiceEndpoint>,
) {
    data class ServiceEndpoint(val host: String, val port: Int)

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val nsdManager: NsdManager = appContext.getSystemService(NsdManager::class.java)
    private var multicastLock: WifiManager.MulticastLock? = null
    private val listener = DiscoveryListener(this)
    private val services = LinkedHashMap<String, NsdServiceInfo>()

    @Volatile
    private var running = false
    private var registered = false
    private var discoveredRequested = false
    private var lastServiceKey: String? = null
    private var lastEmittedPort = -1
    private var lastErrorCode = 0

    private val modernApi: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hasTExtension7()) {
            runCatching { AdbMdnsApi33(nsdManager) }.getOrNull()
        } else {
            null
        }

    private val modernListener: AdbMdnsApi33.Listener by lazy {
        object : AdbMdnsApi33.Listener {
            override fun onServiceUpdated(info: NsdServiceInfo, hosts: List<InetAddress>) {
                handler.post { if (running) handleResolved(info, hosts) }
            }

            override fun onServiceLost(name: String) {
                handler.post {
                    val info = services.values.firstOrNull { it.serviceName == name }
                    if (running && info != null) handleServiceLost(info)
                }
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "ServiceInfoCallback failed for ${info.serviceName}: $errorCode; falling back to resolve")
                handler.post {
                    if (running) enqueueResolve(this@AdbMdns, info)
                }
            }

            override fun onUnregistered(name: String) = Unit
        }
    }

    private val rescanRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (modernApi == null) {
                services.values.toList().forEach { info -> enqueueResolve(this@AdbMdns, info) }
            }
            handler.postDelayed(this, RESCAN_INTERVAL_MS)
        }
    }

    private fun hasTExtension7(): Boolean = runCatching {
        val clazz = Class.forName("android.os.ext.SdkExtensions")
        val method = clazz.getMethod("getExtensionVersion", Int::class.javaPrimitiveType)
        ((method.invoke(null, Build.VERSION_CODES.TIRAMISU) as? Int) ?: 0) >= 7
    }.getOrDefault(false)

    fun start() {
        handler.post {
            if (running) return@post
            running = true
            lastErrorCode = 0
            // ColorOS / Realme UI / EMUI often drop mDNS packets unless the app
            // holds a Wi-Fi multicast lock. aShell You and Shizuku acquire one
            // while discovering the ADB pairing/connect services.
            runCatching {
                if (multicastLock == null) {
                    val wifi = appContext.applicationContext.getSystemService(WifiManager::class.java)
                    multicastLock = wifi?.createMulticastLock("saltfish-adb-mdns")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            }
            startDiscoveryLocked()
            handler.removeCallbacks(rescanRunnable)
            handler.postDelayed(rescanRunnable, RESCAN_INTERVAL_MS)
        }
    }

    private fun startDiscoveryLocked() {
        if (!running || modernApi != null || registered || discoveredRequested) return
        discoveredRequested = true
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Throwable) {
            discoveredRequested = false
            Log.w(TAG, "Unable to start ADB mDNS discovery for $serviceType", error)
            dispatchError(-2)
            scheduleRestartLocked()
        }
    }

    fun stop() {
        handler.post {
            if (!running && !registered && !discoveredRequested) return@post
            running = false
            services.clear()
            handler.removeCallbacks(rescanRunnable)
            runCatching { (modernApi as? AdbMdnsApi33)?.unregisterAll() }
            if (registered) {
                runCatching { nsdManager.stopServiceDiscovery(listener) }
                registered = false
            } else if (discoveredRequested) {
                // Stop may arrive before onDiscoveryStarted; that callback will
                // close the race by stopping discovery as soon as it fires.
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
            discoveredRequested = false
            lastServiceKey = null
            lastEmittedPort = -1
            runCatching { multicastLock?.release() }
            multicastLock = null
        }
    }

    private fun onDiscoveryStart() {
        handler.post {
            registered = true
            discoveredRequested = false
            if (!running) {
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
        }
    }

    private fun onDiscoveryStop() {
        handler.post {
            registered = false
            discoveredRequested = false
            if (running) {
                handler.postDelayed({ startDiscoveryLocked() }, 400L)
            }
        }
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        val key = serviceKey(info)
        handler.post {
            if (!running) return@post
            services[key] = info
            val api33 = modernApi as? AdbMdnsApi33
            if (api33 != null) {
                api33.register(info, modernListener)
            } else {
                enqueueResolve(this@AdbMdns, info)
            }
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        handler.post {
            if (!running) return@post
            handleServiceLost(info)
        }
    }

    private fun handleServiceLost(info: NsdServiceInfo) {
        val key = serviceKey(info)
        services.remove(key)
        if (key == lastServiceKey) {
            lastServiceKey = null
            lastEmittedPort = -1
            observer.onChanged(ServiceEndpoint("", -1))
        }
    }

    private fun handleResolved(info: NsdServiceInfo, hosts: List<InetAddress>? = null) {
        if (!running) return
        val key = serviceKey(info)
        val port = info.port
        if (port !in 1..65535) return
        val resolvedHosts = (hosts ?: bestHosts(info)).filterNotNull()
        // Only accept endpoints advertised by this device. Loopback/private
        // interface comparison is by address bytes so IPv6 scope text cannot
        // cause a false negative.
        if (resolvedHosts.isNotEmpty() && !isLocalAddress(resolvedHosts) && !isLoopback(resolvedHosts)) {
            Log.v(TAG, "Ignoring non-local ADB service ${info.serviceName}: ${resolvedHosts.map { it.hostAddress }}")
            return
        }
        // Keep the same service endpoint if a periodic re-resolve returns the
        // identical port; this avoids spamming observers and notifications.
        if (key == lastServiceKey && port == lastEmittedPort) return
        lastServiceKey = key
        lastEmittedPort = port
        Log.i(TAG, "Resolved $serviceType service ${info.serviceName} on port $port")
        observer.onChanged(ServiceEndpoint("127.0.0.1", port))
    }

    private fun bestHosts(info: NsdServiceInfo): List<InetAddress?> {
        val hosts = mutableListOf<InetAddress?>()
        runCatching {
            val method = info.javaClass.getMethod("getHostAddresses")
            @Suppress("UNCHECKED_CAST")
            (method.invoke(info) as? List<InetAddress>)?.let(hosts::addAll)
        }
        hosts.add(info.host)
        return hosts
    }

    private fun isLoopback(hosts: List<InetAddress>): Boolean = hosts.any { it.isLoopbackAddress }

    private fun isLocalAddress(hosts: List<InetAddress>): Boolean = runCatching {
        val localBytes = NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp }
            .flatMap { it.inetAddresses.asSequence() }
            .map { it.address }
            .toList()
        hosts.any { host ->
            val bytes = host.address
            localBytes.any { it.contentEquals(bytes) }
        }
    }.getOrDefault(false)

    private fun dispatchError(code: Int) {
        if (lastErrorCode == code) return
        lastErrorCode = code
        observer.onChanged(ServiceEndpoint("", code))
    }

    private fun scheduleRestartLocked() {
        if (!running) return
        handler.postDelayed({
            if (running) startDiscoveryLocked()
        }, 1_500L)
    }

    /** Called on the main thread when the process-wide resolver finished an item. */
    internal fun onResolveDone(info: NsdServiceInfo, retry: Boolean) {
        val key = serviceKey(info)
        if (retry && running && services.containsKey(key)) {
            handler.postDelayed({
                if (running) enqueueResolve(this, services[key] ?: info)
            }, 550L)
        }
    }

    internal class DiscoveryListener(private val adbMdns: AdbMdns) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "onDiscoveryStarted: $serviceType")
            adbMdns.onDiscoveryStart()
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")
            adbMdns.handler.post {
                adbMdns.discoveredRequested = false
                adbMdns.dispatchError(-2)
                adbMdns.scheduleRestartLocked()
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "onDiscoveryStopped: $serviceType")
            adbMdns.onDiscoveryStop()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "onStopDiscoveryFailed: $serviceType, $errorCode")
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceFound: ${serviceInfo.serviceName}")
            adbMdns.onServiceFound(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceLost: ${serviceInfo.serviceName}")
            adbMdns.onServiceLost(serviceInfo)
        }
    }

    internal class ResolveListener(
        private val owner: AdbMdns,
        private val info: NsdServiceInfo,
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, errorCode: Int) {
            Log.w(TAG, "onResolveFailed: ${nsdServiceInfo.serviceName}, $errorCode")
            finishResolve(owner, info, retry = true)
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            finishResolve(owner, info, retry = false, resolved = nsdServiceInfo)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
        private const val RESCAN_INTERVAL_MS = 4_000L

        private val mainHandler = Handler(Looper.getMainLooper())
        private const val RESOLVE_TIMEOUT_MS = 8_000L
        private val resolveQueue = ArrayDeque<PendingResolve>()
        private var resolving = false
        private var resolveGeneration = 0
        private var resolveTimeout: Runnable? = null

        private data class PendingResolve(
            val owner: AdbMdns,
            val info: NsdServiceInfo,
            val key: String,
        )

        private fun serviceKey(info: NsdServiceInfo): String =
            "${info.serviceName.orEmpty()}|${info.serviceType.orEmpty()}"

        internal fun enqueueResolve(owner: AdbMdns, info: NsdServiceInfo) {
            mainHandler.post {
                if (!owner.running) return@post
                val key = serviceKey(info)
                if (!resolveQueue.any { it.owner === owner && it.key == key }) {
                    resolveQueue.addLast(PendingResolve(owner, info, key))
                }
                drainResolveQueue()
            }
        }

        private fun drainResolveQueue() {
            if (resolving || resolveQueue.isEmpty()) return
            val next = resolveQueue.removeFirst()
            if (!next.owner.running) {
                drainResolveQueue()
                return
            }
            resolving = true
            val generation = ++resolveGeneration
            val timeout = Runnable {
                if (resolving && resolveGeneration == generation) {
                    Log.w(TAG, "resolveService timed out for ${next.info.serviceName}")
                    resolveTimeout = null
                    resolving = false
                    next.owner.onResolveDone(next.info, retry = true)
                    drainResolveQueue()
                }
            }
            resolveTimeout = timeout
            mainHandler.postDelayed(timeout, RESOLVE_TIMEOUT_MS)
            try {
                next.owner.nsdManager.resolveService(next.info, ResolveListener(next.owner, next.info))
            } catch (error: Throwable) {
                Log.w(TAG, "resolveService threw for ${next.info.serviceName}", error)
                mainHandler.removeCallbacks(timeout)
                resolveTimeout = null
                resolveGeneration++
                resolving = false
                next.owner.onResolveDone(next.info, retry = true)
                drainResolveQueue()
            }
        }

        private fun finishResolve(
            owner: AdbMdns,
            info: NsdServiceInfo,
            retry: Boolean,
            resolved: NsdServiceInfo? = null,
        ) {
            mainHandler.post {
                resolveTimeout?.let(mainHandler::removeCallbacks)
                resolveTimeout = null
                resolveGeneration++
                resolving = false
                if (resolved != null) {
                    owner.handleResolved(resolved)
                }
                owner.onResolveDone(info, retry)
                // Drain the next queued service only after the current callback
                // has been fully processed.
                drainResolveQueue()
            }
        }
    }
}