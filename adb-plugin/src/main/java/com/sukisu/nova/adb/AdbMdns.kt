/* Adapted from RikkaApps/Shizuku, aShell You (Apache-2.0), and the real
 * YHL/月虹 `AdbMdns` discovery flow; see LICENSE and upstream source attribution. */
package com.sukisu.nova.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Local ADB mDNS discovery.
 *
 * This intentionally follows the real YHL/月虹 implementation:
 * `NsdManager.discoverServices()` + `resolveService()` only. The API 33+
 * `ServiceInfoCallback` path was removed because it can silently fail or
 * conflict with `resolveService` on newer OEM builds; a 2-second watchdog
 * restarts discovery if `onDiscoveryStarted` never arrives, and a periodic
 * re-resolve keeps port changes visible.
 *
 * Android 10–13 only permits one outstanding `resolveService()` request per
 * process. Pairing and connect discovery run together, so every resolve is
 * serialized through one process-wide queue. A stopped owner's queued/active
 * resolve is cancelled lazily so rapid screen leave/re-enter cannot poison
 * later discovery attempts.
 */
fun interface AdbMdnsObserver<T> {
    fun onChanged(value: T)
}

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val observer: AdbMdnsObserver<ServiceEndpoint>,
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
    private var discoveryStarted = false
    private var discoveryRequested = false
    private var lastServiceKey: String? = null
    private var lastEmittedPort = -1
    private var lastErrorCode = 0

    private val rescanRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            services.values.toList().forEach { info -> enqueueResolve(this@AdbMdns, info) }
            handler.postDelayed(this, RESCAN_INTERVAL_MS)
        }
    }

    private val discoveryWatchdog = object : Runnable {
        override fun run() {
            if (!running) return
            if (!discoveryStarted) {
                // Match YHL: retry discoverServices after 2 s when the first
                // start callback was dropped or ignored by the framework.
                discoveryRequested = false
                startDiscoveryLocked()
            }
            handler.postDelayed(this, DISCOVERY_WATCHDOG_MS)
        }
    }

    fun start() {
        handler.post {
            if (running) return@post
            running = true
            lastErrorCode = 0
            discoveryStarted = false
            discoveryRequested = false
            acquireMulticastLock()
            startDiscoveryLocked()
            handler.removeCallbacks(discoveryWatchdog)
            handler.postDelayed(discoveryWatchdog, DISCOVERY_WATCHDOG_MS)
            handler.removeCallbacks(rescanRunnable)
            handler.postDelayed(rescanRunnable, RESCAN_INTERVAL_MS)
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                val wifi = appContext.applicationContext.getSystemService(WifiManager::class.java)
                multicastLock = wifi?.createMulticastLock("saltfish-adb-mdns")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun startDiscoveryLocked() {
        if (!running || discoveryStarted || discoveryRequested) return
        discoveryRequested = true
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Throwable) {
            discoveryRequested = false
            Log.w(TAG, "Unable to start ADB mDNS discovery for $serviceType", error)
            dispatchError(-2)
            scheduleRestartLocked()
        }
    }

    fun stop() {
        handler.post {
            if (!running && !discoveryStarted && !discoveryRequested) return@post
            running = false
            services.clear()
            handler.removeCallbacks(rescanRunnable)
            handler.removeCallbacks(discoveryWatchdog)
            if (discoveryStarted || discoveryRequested) {
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
            discoveryStarted = false
            discoveryRequested = false
            lastServiceKey = null
            lastEmittedPort = -1
            runCatching { multicastLock?.release() }
            multicastLock = null
            cancelResolveFor(this)
        }
    }

    private fun onDiscoveryStart() {
        handler.post {
            discoveryStarted = true
            discoveryRequested = false
            if (!running) {
                runCatching { nsdManager.stopServiceDiscovery(listener) }
                discoveryStarted = false
            }
        }
    }

    private fun onDiscoveryStop() {
        handler.post {
            discoveryStarted = false
            discoveryRequested = false
            if (running) {
                handler.postDelayed({ startDiscoveryLocked() }, 400L)
            }
        }
    }

    private fun onStartDiscoveryFailed(errorCode: Int) {
        handler.post {
            discoveryStarted = false
            discoveryRequested = false
            if (errorCode == FAILURE_PERMISSION_DENIED) {
                // API 37 local-network protection. Do not spin forever.
                Log.w(TAG, "ADB mDNS discovery permission denied for $serviceType ($errorCode)")
                running = false
                handler.removeCallbacks(discoveryWatchdog)
                handler.removeCallbacks(rescanRunnable)
                runCatching { multicastLock?.release() }
                multicastLock = null
                dispatchError(-7)
                return@post
            }
            Log.w(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")
            dispatchError(-2)
            scheduleRestartLocked()
        }
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        handler.post {
            if (!running) return@post
            val key = serviceKey(info)
            services[key] = info
            enqueueResolve(this@AdbMdns, info)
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

    private fun handleResolved(info: NsdServiceInfo) {
        if (!running) return
        val key = serviceKey(info)
        val port = info.port
        if (port !in 1..65535) return
        val hosts = resolvedHosts(info)
        // Reject a service advertised by another device on the LAN. Empty host
        // lists are allowed because the ADB handshake verifies the endpoint.
        if (hosts.isNotEmpty() && hosts.none { isLocalOrLoopback(it) }) {
            Log.v(TAG, "Ignoring non-local ADB service ${info.serviceName}: ${hosts.map { it.hostAddress }}")
            return
        }
        if (key == lastServiceKey && port == lastEmittedPort) return
        lastServiceKey = key
        lastEmittedPort = port
        Log.i(TAG, "Resolved $serviceType service ${info.serviceName} on port $port")
        observer.onChanged(ServiceEndpoint("127.0.0.1", port))
    }

    private fun resolvedHosts(info: NsdServiceInfo): List<InetAddress> {
        val hosts = ArrayList<InetAddress>()
        runCatching {
            val method = info.javaClass.getMethod("getHostAddresses")
            @Suppress("UNCHECKED_CAST")
            (method.invoke(info) as? List<InetAddress>)?.forEach { address ->
                if (address != null) hosts.add(address)
            }
        }
        runCatching { info.host?.let { hosts.add(it) } }
        return hosts
    }

    private fun isLocalOrLoopback(host: InetAddress): Boolean {
        if (host.isLoopbackAddress || host.isAnyLocalAddress) return true
        return runCatching {
            val bytes = host.address
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp }
                .flatMap { it.inetAddresses.asSequence() }
                .any { it.address.contentEquals(bytes) }
        }.getOrDefault(false)
    }

    private fun dispatchError(code: Int) {
        if (lastErrorCode == code) return
        lastErrorCode = code
        observer.onChanged(ServiceEndpoint("", code))
    }

    private fun scheduleRestartLocked() {
        if (!running) return
        handler.postDelayed({
            if (running && !discoveryStarted) startDiscoveryLocked()
        }, 1_200L)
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
            adbMdns.onStartDiscoveryFailed(errorCode)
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
        private val generation: Long,
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, errorCode: Int) {
            Log.w(TAG, "onResolveFailed: ${nsdServiceInfo.serviceName}, $errorCode")
            finishResolve(owner, info, generation, retry = true, resolved = null)
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            finishResolve(owner, info, generation, retry = false, resolved = nsdServiceInfo)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
        private const val RESCAN_INTERVAL_MS = 3_500L
        private const val DISCOVERY_WATCHDOG_MS = 2_000L
        private const val RESOLVE_TIMEOUT_MS = 3_500L
        private const val FAILURE_PERMISSION_DENIED = 7

        private val mainHandler = Handler(Looper.getMainLooper())
        private val resolveQueue = ArrayDeque<PendingResolve>()
        private var resolving = false
        private var activeOwner: AdbMdns? = null
        private var activeKey: String? = null
        private var resolveGeneration = 0L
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
                val alreadyQueued = resolveQueue.any { it.owner === owner && it.key == key }
                val alreadyResolving = resolving && activeOwner === owner && activeKey == key
                if (!alreadyQueued && !alreadyResolving) {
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
            activeOwner = next.owner
            activeKey = next.key
            val generation = ++resolveGeneration
            val timeout = Runnable {
                if (resolving && resolveGeneration == generation) {
                    Log.w(TAG, "resolveService timed out for ${next.info.serviceName}")
                    resolveTimeout = null
                    resolving = false
                    activeOwner = null
                    activeKey = null
                    next.owner.onResolveDone(next.info, retry = true)
                    drainResolveQueue()
                }
            }
            resolveTimeout = timeout
            mainHandler.postDelayed(timeout, RESOLVE_TIMEOUT_MS)
            try {
                next.owner.nsdManager.resolveService(
                    next.info,
                    ResolveListener(next.owner, next.info, generation),
                )
            } catch (error: Throwable) {
                Log.w(TAG, "resolveService threw for ${next.info.serviceName}", error)
                if (resolveGeneration == generation) {
                    mainHandler.removeCallbacks(timeout)
                    resolveTimeout = null
                    resolveGeneration++
                    resolving = false
                    activeOwner = null
                    activeKey = null
                    next.owner.onResolveDone(next.info, retry = true)
                    mainHandler.postDelayed({ drainResolveQueue() }, 250L)
                }
            }
        }

        internal fun cancelResolveFor(owner: AdbMdns) {
            resolveQueue.removeAll { it.owner === owner }
            if (resolving && activeOwner === owner) {
                resolveTimeout?.let(mainHandler::removeCallbacks)
                resolveTimeout = null
                resolveGeneration++
                resolving = false
                activeOwner = null
                activeKey = null
                mainHandler.postDelayed({ drainResolveQueue() }, 180L)
            }
        }

        private fun finishResolve(
            owner: AdbMdns,
            info: NsdServiceInfo,
            generation: Long,
            retry: Boolean,
            resolved: NsdServiceInfo?,
        ) {
            mainHandler.post {
                if (generation != resolveGeneration || !resolving) return@post
                resolveTimeout?.let(mainHandler::removeCallbacks)
                resolveTimeout = null
                resolveGeneration++
                resolving = false
                activeOwner = null
                activeKey = null
                if (resolved != null) {
                    owner.handleResolved(resolved)
                }
                owner.onResolveDone(info, retry)
                drainResolveQueue()
            }
        }
    }
}