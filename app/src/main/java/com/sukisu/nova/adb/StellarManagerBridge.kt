package com.sukisu.nova.adb

import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import com.stellar.api.BinderContainer
import com.stellar.server.IStellarService
import roro.stellar.StellarApiConstants

/** 接收内嵌 Stellar 服务回传的 IStellarService Binder，并回传权限确认结果。 */
object StellarManagerBridge {
    private const val TAG = "StellarManagerBridge"
    private const val KEY_BINDER = "roro.stellar.manager.intent.extra.BINDER"

    private val waitLock = Object()

    @Volatile
    private var service: IStellarService? = null

    @Volatile
    var binderReceivedAt: Long = 0L
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun onBinderReceived(extras: Bundle?): Boolean {
        if (extras == null) {
            lastError = "sendBinder extras=null"
            return false
        }
        val container = runCatching {
            // The bundle crosses a process boundary: without setting the app
            // class loader, unmarshalling com.stellar.api.BinderContainer fails
            // with ClassNotFoundException and the real service Binder is lost.
            extras.classLoader = BinderContainer::class.java.classLoader
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(KEY_BINDER, BinderContainer::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelable(KEY_BINDER)
            }
        }.onFailure {
            lastError = "read BinderContainer failed: ${it.javaClass.simpleName}: ${it.message}"
            Log.w(TAG, lastError, it)
        }.getOrNull()
        if (container == null) {
            if (lastError.isBlank()) lastError = "BinderContainer missing"
            Log.w(TAG, lastError)
            return false
        }
        val binder: IBinder = container.binder ?: run {
            lastError = "BinderContainer.binder=null"
            return false
        }
        val parsed = IStellarService.Stub.asInterface(binder)
        if (parsed == null || !binder.isBinderAlive) {
            lastError = "IStellarService binder not alive"
            return false
        }
        service = parsed
        binderReceivedAt = System.currentTimeMillis()
        lastError = ""
        synchronized(waitLock) { (waitLock as java.lang.Object).notifyAll() }
        Log.i(TAG, "embedded Stellar service binder received")
        return true
    }

    /** Waits until StellarService has pushed its real binder to the manager provider. */
    fun awaitService(timeoutMs: Long = 6000L): IStellarService? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(waitLock) {
            while (true) {
                val current = service
                if (current != null) {
                    val binder = current.asBinder()
                    if (binder == null || !binder.isBinderAlive) {
                        service = null
                    } else {
                        return current
                    }
                }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return null
                runCatching { (waitLock as java.lang.Object).wait(remaining.coerceAtMost(250L)) }
            }
        }
    }

    fun hasService(): Boolean = awaitService(50L) != null

    fun currentBinderContainer(): BinderContainer? {
        val svc = awaitService(80L) ?: return null
        val binder = svc.asBinder() ?: return null
        if (!binder.isBinderAlive) return null
        return runCatching { BinderContainer(binder) }.getOrNull()
    }

    /** External flag values: Stellar 0/1/2 = ask/grant, Shizuku 0/2/4 = ask/grant/deny. */
    fun getFlagForUid(uid: Int, permission: String): Int? {
        val svc = awaitService(2500L) ?: return null
        return runCatching { svc.getFlagForUid(uid, permission) }
            .onFailure {
                lastError = "getFlagForUid failed: ${it.javaClass.simpleName}: ${it.message}"
                Log.w(TAG, lastError, it)
            }
            .getOrNull()
    }

    fun updateFlagForUid(uid: Int, permission: String, flag: Int): Boolean {
        val svc = awaitService(2500L) ?: run {
            lastError = "updateFlagForUid: Stellar service binder unavailable"
            Log.w(TAG, lastError)
            return false
        }
        return runCatching {
            svc.updateFlagForUid(uid, permission, flag)
            true
        }.onFailure {
            lastError = "updateFlagForUid failed: ${it.javaClass.simpleName}: ${it.message}"
            Log.w(TAG, lastError, it)
        }.getOrDefault(false)
    }

    fun attachUserService(clientBinder: IBinder?, extras: Bundle?): Boolean {
        val svc = awaitService(2500L) ?: return false
        if (clientBinder == null) return false
        return runCatching {
            svc.attachUserService(clientBinder, extras ?: Bundle())
            true
        }.onFailure {
            lastError = "attachUserService failed: ${it.message}"
            Log.w(TAG, lastError, it)
        }.getOrDefault(false)
    }

    fun dispatchPermissionResult(
        uid: Int,
        pid: Int,
        requestCode: Int,
        allowed: Boolean,
        onetime: Boolean,
        permission: String,
    ): Boolean {
        val svc = awaitService(6000L) ?: run {
            lastError = "dispatchPermissionResult: Stellar service binder unavailable"
            Log.w(TAG, lastError)
            return false
        }
        val data = Bundle().apply {
            putBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
            putBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime)
            putString(StellarApiConstants.REQUEST_PERMISSION_REPLY_PERMISSION, permission)
        }
        return runCatching {
            svc.dispatchPermissionConfirmationResult(uid, pid, requestCode, data)
            true
        }.onFailure {
            lastError = "dispatch failed: ${it.javaClass.simpleName}: ${it.message}"
            Log.w(TAG, lastError, it)
        }.getOrDefault(false)
    }
}
