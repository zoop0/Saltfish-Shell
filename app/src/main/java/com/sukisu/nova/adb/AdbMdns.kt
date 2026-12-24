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

    fun start() {
        if (running) return
        running = true
        if (!registered) {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stop() {
        if (!running) return
        running = false
        resolveQueue.clear()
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
        val resolvedHost = resolvedService.host?.hostAddress
        // Android may format the same IPv6 address differently when one side
        // includes an interface scope (for example, "%wlan0"). Compare address
        // bytes instead of textual hostAddress values so the local adbd endpoint
        // is not discarded during the TLS-connect discovery phase.
        val resolvedAddress = resolvedHost
            ?.substringBefore('%')
            ?.let { host -> runCatching { InetAddress.getByName(host).address }.getOrNull() }
        val belongsToThisDevice = runCatching {
            resolvedAddress != null && NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .any { networkInterface ->
                    networkInterface.inetAddresses
                        .asSequence()
                        .any { resolvedAddress.contentEquals(it.address) }
                }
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
