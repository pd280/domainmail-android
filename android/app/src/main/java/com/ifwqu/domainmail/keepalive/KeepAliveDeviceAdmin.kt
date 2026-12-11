package com.ifwqu.domainmail.keepalive

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * 设备管理员只是让 MIUI 设置页里的「强行停止」按钮变灰（普通清理不受影响），
 * 属于便宜的加分项，不产生任何权限弹窗，也不会碰用户数据 —— policies 里只声明了 force-lock。
 */
class KeepAliveDeviceAdmin : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        KeepAlive.ensureStarted(context)
    }
}
