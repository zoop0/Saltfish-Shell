package com.sukisu.nova.adb

import android.os.Bundle
import android.os.IBinder
import com.stellar.api.BinderContainer
import com.stellar.server.IStellarService
import roro.stellar.StellarApiConstants

/** 接收内嵌 Stellar 服务回传的 IStellarService Binder，并回传权限确认结果。 */
object StellarManagerBridge {
    @Volatile
    private var service: IStellarService? = null

    @Volatile
    var binderReceivedAt: Long = 0L
        private set

    fun onBinderReceived(extras: Bundle?): Boolean {
        val container = runCatching {
            @Suppress("DEPRECATION")
            extras?.getParcelable<BinderContainer>("roro.stellar.manager.intent.extra.BINDER")
        }.getOrNull() ?: return false
        val binder: IBinder = container.binder ?: return false
        service = IStellarService.Stub.asInterface(binder)
        binderReceivedAt = System.currentTimeMillis()
        return service != null
    }

    fun dispatchPermissionResult(
        uid: Int,
        pid: Int,
        requestCode: Int,
        allowed: Boolean,
        onetime: Boolean,
        permission: String,
    ): Boolean {
        val svc = service ?: return false
        val data = Bundle().apply {
            putBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
            putBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, onetime)
            putString(StellarApiConstants.REQUEST_PERMISSION_REPLY_PERMISSION, permission)
        }
        return runCatching {
            svc.dispatchPermissionConfirmationResult(uid, pid, requestCode, data)
            true
        }.getOrDefault(false)
    }
}
