package com.ifwqu.domainmail.keepalive

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 系统级兜底：周期性 Job（跑在 :daemon 进程）。
 *
 * 这是整套方案里最"官方"的一条复活链路 —— 应用被划掉、被冻结、被低内存回收之后，
 * JobScheduler 到期仍会把进程拉起来执行这个 Job（这也是 Android 官方唯一承诺的定时后台执行方式）。
 * Job 触发 → 进程被创建 → bindService 把主服务连回来 → 主服务 onCreate 重新升前台。
 */
class KeepAliveJobService : JobService() {

    private val handler = Handler(Looper.getMainLooper())
    private var connection: ServiceConnection? = null
    private var bound = false

    override fun onStartJob(params: JobParameters?): Boolean {
        if (params == null) return false
        if (!KeepAlive.isEnabled(this)) {
            jobFinished(params, false)
            return false
        }

        try {
            startService(Intent(this, KeepAliveDaemonService::class.java))
        } catch (_: Throwable) {
        }

        rebindMain()
        KeepAlive.scheduleAlarm(this)

        // Job 已经干完活，进程留 10 秒等主服务把前台通知挂上再放手。
        handler.postDelayed({
            release()
            jobFinished(params, false)
        }, 10_000L)
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        release()
        return true
    }

    private fun rebindMain() {
        if (bound) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        connection = conn
        bound = try {
            bindService(Intent(this, KeepAliveService::class.java), conn, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
            false
        }
    }

    private fun release() {
        val conn = connection ?: return
        if (bound) {
            try {
                unbindService(conn)
            } catch (_: Throwable) {
            }
        }
        bound = false
        connection = null
    }
}
