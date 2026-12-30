package com.sukisu.nova.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 接收同签名插件的激活结果广播；其他应用因签名级权限无法伪造。 */
class ActivationResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ActivationResult.ACTION) return
        runCatching { ActivationResult.apply(context.applicationContext, intent) }
    }
}
