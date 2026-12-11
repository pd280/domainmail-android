package com.ifwqu.domainmail.keepalive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 所有能把保活"重新点燃"的外部事件都收在这里：
 *  - 开机完成 / 应用被覆盖安装：Android 明确豁免后台启动前台服务的场景；
 *  - 精确闹钟到期：每 15 分钟一次的自我校准；
 *  - 插上电源：MIUI 在充电时省电策略会放宽，是顺便拉活的好时机；
 *  - 通知上的「关闭后台常驻」按钮。
 */
class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            KeepAlive.ACTION_STOP -> KeepAlive.stop(context)
            KeepAlive.ACTION_ALARM -> {
                if (!KeepAlive.isEnabled(context)) return
                KeepAlive.start(context)
                KeepAlive.scheduleAlarm(context)
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_POWER_CONNECTED -> KeepAlive.ensureStarted(context)
        }
    }
}
