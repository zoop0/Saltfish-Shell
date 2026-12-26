/* Adapted from RikkaApps/Shizuku (Apache-2.0); see LICENSE and upstream source attribution. */
package com.sukisu.nova.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context, private val serviceType: String,
    private val observer: Observer<ServiceEndpoint>
) {

    data class ServiceEndpoint(val host: String, val port: Int)

    private var registered = false
    private var running = false
    private var resolving = false
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var serviceName: String? = null
    private val listener = DiscoveryListener(this)
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)
    private val modernApi: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hasTExtension7()) {
            runCatching { AdbMdnsApi33(nsdManager) }.getOrNull()
        } else {
            null
        }

    private fun hasTExtension7(): Boolean = runCatching {
        val clazz = Class.forName("android.os.ext.SdkExtensions")
        val method = clazz.getMethod("getExtensionVersion", Int::class.javaPrimitiveType)
        ((method.invoke(null, Build.VERSION_CODES.TIRAMISU) as? Int) ?: 0) >= 7
    }.getOrDefault(false)

    private val modernListener: AdbMdnsApi33.Listener by lazy {
        object : AdbMdnsApi33.Listener {
            override fun onServiceUpdated(info: NsdServiceInfo, hosts: List<InetAddress>) {
                if (running) onServiceResolvedWithHosts(info, hosts)
            }

            override fun onServiceLost(name: String) {
                if (running && serviceName == name) observer.onChanged(ServiceEndpoint("", -1))
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "ServiceInfoCallback failed for ${info.serviceName}: $errorCode; falling back to resolve")
                if (running) {
                    resolveQueue.addLast(info)
                    resolveNext()
                }
            }

            override fun onUnregistered(name: String) = Unit
        }
    }

    fun start() {
        if (running) return
        running = true
        if (!registered) {
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (error: Throwable) {
                running = false
                Log.w(TAG, "Unable to start ADB mDNS discovery", error)
                observer.onChanged(ServiceEndpoint("", -2))
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        resolveQueue.clear()
        runCatching { (modernApi as? AdbMdnsApi33)?.unregisterAll() }
        // Discovery callbacks are asynchronous. Stop even if onDiscoveryStarted
        // has not arrived yet; the matching callback also closes that race below.
        runCatching { nsdManager.stopServiceDiscovery(listener) }
    }

    private fun onDiscoveryStart() {
        registered = true
        if (!running) runCatching { nsdManager.stopServiceDiscovery(listener) }
    }

    private fun onDiscoveryStop() {
        registered = false
        // Starting a new pairing attempt while the previous stop was still in
        // flight used to leave discovery stopped forever. Resume if requested.
        if (running) {
            runCatching { nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
                .onFailure {
                    running = false
                    observer.onChanged(ServiceEndpoint("", -2))
                }
        }
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        if (!running) return
        val api33 = if (modernApi != null) modernApi as? AdbMdnsApi33 else null
        if (api33 != null) {
            // Android 13+ (with extension 7+) can receive host/port updates without
            // blocking on a single serialized resolveService call. This is the same
            // strategy aShell You uses to survive devices that throttle legacy NSD.
            api33.register(info, modernListener)
            return
        }
        // Android < 14 allows only one active resolveService() call. Multiple
        // advertised ADB endpoints (for example a stale pairing dialog) used to
        // make every later resolve fail with FAILURE_ALREADY_ACTIVE, so queue them.
        resolveQueue.addLast(info)
        resolveNext()
    }

    private fun resolveNext() {
        if (!running) {
            resolveQueue.clear()
            return
        }
        if (resolving) return
        val info = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsdManager.resolveService(info, ResolveListener(this))
        } catch (error: Throwable) {
            Log.w(TAG, "Unable to resolve ${info.serviceName}", error)
            resolving = false
            resolveNext()
        }
    }

    private fun onResolveFinished() {
        resolving = false
        if (!running) {
            resolveQueue.clear()
        } else {
            resolveNext()
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (running && info.serviceName == serviceName) observer.onChanged(ServiceEndpoint("", -1))
    }

    private fun onServiceResolved(resolvedService: NsdServiceInfo) {
        onResolveFinished()
        onServiceResolvedWithHosts(resolvedService, listOfNotNull(resolvedService.host))
    }

    private fun onServiceResolvedWithHosts(resolvedService: NsdServiceInfo, hosts: List<InetAddress>) {
        // Android may format the same IPv6 address differently when one side
        // includes an interface scope (for example, "%wlan0"). Compare address
        // bytes instead of textual hostAddress values so the local adbd endpoint
        // is not discarded during the TLS-connect discovery phase.
        val resolvedAddresses = hosts.mapNotNull { address ->
            runCatching { InetAddress.getByName(address.hostAddress.orEmpty().substringBefore('%')).address }.getOrNull()
        }
        val belongsToThisDevice = runCatching {
            resolvedAddresses.isNotEmpty() && NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .any { local -> resolvedAddresses.any { it.contentEquals(local.address) } }
        }.getOrDefault(false)
        // Match Shizuku's discovery rule: accept only an ADB service whose
        // advertised port is already bound on this device.
        if (running && belongsToThisDevice && resolvedService.port in 1..65535 &&
            isPortInUseOnLoopback(resolvedService.port)
        ) {
            serviceName = resolvedService.serviceName
            // Shizuku connects to the local adbd endpoint through loopback;
            // this avoids NSD interface-address and IPv6 scope mismatches.
            observer.onChanged(ServiceEndpoint("127.0.0.1", resolvedService.port))
        }
    }

    private fun isPortInUseOnLoopback(port: Int): Boolean = try {
        ServerSocket().use { socket ->
            socket.reuseAddress = false
            socket.bind(InetSocketAddress("127.0.0.1", port), 1)
            false
        }
    } catch (_: IOException) {
        true
    } catch (error: SecurityException) {
        Log.w(TAG, "Unable to verify local ADB port $port", error)
        false
    }

    internal class DiscoveryListener(private val adbMdns: AdbMdns) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "onDiscoveryStarted: $serviceType")

            adbMdns.onDiscoveryStart()
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")
            adbMdns.observer.onChanged(ServiceEndpoint("", -2))
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "onDiscoveryStopped: $serviceType")

            adbMdns.onDiscoveryStop()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStopDiscoveryFailed: $serviceType, $errorCode")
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

    internal class ResolveListener(private val adbMdns: AdbMdns) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) {
            Log.w(TAG, "onResolveFailed: ${nsdServiceInfo.serviceName}, $i")
            adbMdns.onResolveFinished()
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            adbMdns.onServiceResolved(nsdServiceInfo)
        }

    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
    }
}
