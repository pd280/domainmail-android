package com.ifwqu.domainmail.keepalive

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 只用来"被系统重建"，不读取任何窗口内容（canRetrieveWindowContent=false）。
 *
 * 这是 Android 上唯一由系统负责重启的常驻组件：进程被清理后，系统的
 * AccessibilityManagerService 会重新 bind 它，onServiceConnected 就是我们复活主服务的时机。
 * 这也是为什么在 MIUI 上它比双进程守护管用得多。
 */
class KeepAliveAccessibility : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        KeepAlive.ensureStarted(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不监听、不注入、不读屏，纯占位拉活。
    }

    override fun onInterrupt() {
    }
}
