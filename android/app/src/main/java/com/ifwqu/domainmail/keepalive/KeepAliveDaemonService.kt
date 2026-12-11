package com.ifwqu.domainmail.keepalive

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Binder

/**
 * 守护进程（android:process=":daemon"）。
 *
 * 它只做一件事：持有到主服务的绑定。进程 A 死了，进程 B 的 onServiceDisconnected 会立刻回来，
 * 这时用 BIND_AUTO_CREATE 重新 bind —— 注意这是**不经过 startForegroundService 的进程拉起**，
 * 因此不受 Android 12+ 的后台启动前台服务限制，主服务在 onCreate 里自己升前台即可。
 *
 * 附带说明（诚实版）：Android 8 以后双进程守护的"互相拉活"并没有老版本那么神，
 * 真正管用的是 JobScheduler（系统级重试）和无障碍服务（系统负责重建）。这里保留双进程是因为
 * 成本很低、能抢到几秒的复活时间窗口，而不是因为它能对抗厂商的一键清理。
 */
class KeepAliveDaemonService : Service() {

    private val binder = Binder()
    private val handler = Handler(Looper.getMainLooper())
    private var bound = false
    private var rebinding = false

    private val mainConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bound = true
            rebinding = false
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            scheduleRebind()
        }

        override fun onBindingDied(name: ComponentName?) {
            bound = false
            scheduleRebind()
        }
    }

    private val rebindTask = Runnable {
        rebinding = false
        bindMain()
    }

    override fun onCreate() {
        super.onCreate()
        KeepAlive.createChannel(this)
        bindMain()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!KeepAlive.isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        bindMain()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unbindMain()
        super.onDestroy()
    }

    private fun bindMain() {
        if (bound || rebinding) return
        if (!KeepAlive.isEnabled(this)) return
        val intent = Intent(this, KeepAliveService::class.java)
        // BIND_AUTO_CREATE  对方进程不在时由系统创建（这是"拉活"的真正来源）
        // BIND_ABOVE_CLIENT 让被绑服务的优先级高于客户端自己（借鉴 KeepAlivePerfect 的做法）
        // BIND_IMPORTANT    对用户重要的绑定，LMK 更晚动手
        val flags = Context.BIND_AUTO_CREATE or Context.BIND_ABOVE_CLIENT or Context.BIND_IMPORTANT
        bound = try {
            bindService(intent, mainConnection, flags)
        } catch (_: Throwable) {
            false
        }
        if (!bound) scheduleRebind()
    }

    private fun unbindMain() {
        if (!bound) return
        try {
            unbindService(mainConnection)
        } catch (_: Throwable) {
        }
        bound = false
    }

    /** 隔 3 秒再试，避免主服务反复失败时把 CPU 打满。 */
    private fun scheduleRebind() {
        if (rebinding) return
        rebinding = true
        handler.removeCallbacks(rebindTask)
        handler.postDelayed(rebindTask, 3000L)
    }
}
