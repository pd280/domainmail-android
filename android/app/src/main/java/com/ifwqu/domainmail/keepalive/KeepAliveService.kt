package com.ifwqu.domainmail.keepalive

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.MediaPlayer
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ifwqu.domainmail.R

/**
 * 主通道：前台服务（foregroundServiceType=specialUse）。
 *
 * 为什么是 specialUse 而不是 dataSync：
 *  - dataSync 在 Android 15 上被限制为每 24 小时最多 6 小时可见；
 *  - Android 15 还禁止从 BOOT_COMPLETED 接收器启动 dataSync 类型的前台服务，开机自启会直接失败。
 *  specialUse 两个坑都躲开了，代价只是上架 Google Play 时要写用途说明（本项目侧载分发，不受影响）。
 */
class KeepAliveService : Service() {

    // 必须是真实 Binder：返回 null 时系统走 onNullBinding，守护进程永远收不到
    // onServiceDisconnected，双进程互拉就失效了。
    private val binder = Binder()
    private var silentPlayer: MediaPlayer? = null
    private var screenReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        KeepAlive.processAlive = true
        KeepAlive.createChannel(this)
        enterForeground()

        // 主服务已处于前台状态，此时拉起守护进程不受 Android 8+ 后台限制。
        try {
            startService(Intent(this, KeepAliveDaemonService::class.java))
        } catch (_: Throwable) {
        }

        syncSilentAudio()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == KeepAlive.ACTION_STOP) {
            KeepAlive.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!KeepAlive.foreground) enterForeground()
        syncSilentAudio()
        KeepAlive.scheduleAlarm(this)
        KeepAlive.scheduleJob(this)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 从最近任务划掉：MIUI 会连进程一起清，这里只能把兜底链路补齐，等闹钟 / Job 复活。
        if (KeepAlive.isEnabled(this)) {
            KeepAlive.scheduleAlarm(this)
            KeepAlive.scheduleJob(this)
            try {
                startService(Intent(this, KeepAliveDaemonService::class.java))
            } catch (_: Throwable) {
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        KeepAlive.processAlive = false
        KeepAlive.foreground = false
        stopSilentAudio()
        if (KeepAlive.isEnabled(this)) {
            KeepAlive.scheduleAlarm(this)
            KeepAlive.scheduleJob(this)
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------- 静音防冻结

    /**
     * 息屏时循环播放 0 音量音频：系统会把这个进程标成"正在播放"，MIUI 的省电策略不会冻结它。
     * 亮屏立刻暂停，避免白白唤醒 CPU。开关在设置页，默认开。
     */
    private fun syncSilentAudio() {
        if (!KeepAlive.silentAudioEnabled(this)) {
            stopSilentAudio()
            return
        }
        if (screenReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> playSilent()
                        Intent.ACTION_SCREEN_ON -> pauseSilent()
                    }
                }
            }
            screenReceiver = receiver
            try {
                ContextCompat.registerReceiver(
                    this,
                    receiver,
                    IntentFilter().apply {
                        addAction(Intent.ACTION_SCREEN_OFF)
                        addAction(Intent.ACTION_SCREEN_ON)
                    },
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } catch (_: Throwable) {
            }
        }
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive == false) playSilent() else pauseSilent()
    }

    private fun playSilent() {
        if (!KeepAlive.silentAudioEnabled(this)) return
        try {
            if (silentPlayer == null) {
                silentPlayer = MediaPlayer.create(this, R.raw.keepalive_silence)?.apply {
                    setVolume(0f, 0f)
                    isLooping = true
                }
            }
            val player = silentPlayer ?: return
            if (!player.isPlaying) player.start()
        } catch (_: Throwable) {
        }
    }

    private fun pauseSilent() {
        try {
            val player = silentPlayer ?: return
            if (player.isPlaying) player.pause()
        } catch (_: Throwable) {
        }
    }

    private fun stopSilentAudio() {
        try {
            silentPlayer?.let {
                if (it.isPlaying) it.pause()
                it.release()
            }
        } catch (_: Throwable) {
        }
        silentPlayer = null
        try {
            screenReceiver?.let { unregisterReceiver(it) }
        } catch (_: Throwable) {
        }
        screenReceiver = null
    }

    private fun enterForeground() {
        val notification = KeepAlive.buildNotification(this)
        // 类型必须与 AndroidManifest 里声明的 "dataSync|specialUse" 匹配：
        // API 33 及以下不认识 specialUse（Android 14 才引入），走 dataSync 才是这个 ROM 上的正确类型；
        // API 34+ 反过来，dataSync 在 Android 15 上有 6 小时上限。
        val type = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, KeepAlive.NOTIFICATION_ID, notification, type)
            } else {
                startForeground(KeepAlive.NOTIFICATION_ID, notification)
            }
            KeepAlive.foreground = true
        } catch (_: Throwable) {
            // Android 12+ 在后台调用 startForeground 会抛 ForegroundServiceStartNotAllowedException。
            // 此时服务退化为普通绑定服务：进程还活着，等用户解锁 / 闹钟触发再升回前台。
            KeepAlive.foreground = false
        }
    }
}
