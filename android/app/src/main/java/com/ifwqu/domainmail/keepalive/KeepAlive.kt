package com.ifwqu.domainmail.keepalive

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ifwqu.domainmail.MainActivity
import com.ifwqu.domainmail.R
import java.io.File

/**
 * 后台保活模块的唯一入口。
 *
 * 设计原则（Android 8 ~ 15 的真实约束）：
 *  1. 前台服务是唯一"系统保证不随便杀"的进程形态，所以主通道是 [KeepAliveService]；
 *  2. 前台服务的存活取决于厂商省电策略，所以必须让用户把「自启动 / 省电无限制 / 电池优化」放开；
 *  3. 被杀了要有东西把它拉回来：双进程互相 bind（进程级）+ JobScheduler（系统级）+ 精确闹钟（时间级），
 *     三条链路任意一条活下来就能复活主服务；
 *  4. 无障碍服务由系统负责重建，是唯一"系统主动重启"的机制，所以作为最高档兜底；
 *  5. 设备管理员只是让「强行停止」按钮失效，不提升优先级，属于便宜的加分项。
 *
 * 所有可能抛异常的系统调用都做了捕获：Android 12+ 后台启动前台服务会抛
 * ForegroundServiceStartNotAllowedException，宁可降级也不能崩。
 */
object KeepAlive {

    /** 通知渠道：低重要性，不响不震，但不能是 MIN（否则部分 ROM 会折叠掉前台服务通知）。 */
    const val CHANNEL_ID = "dm_keepalive"
    const val NOTIFICATION_ID = 3405
    const val ALARM_RC = 3405
    const val JOB_ID = 3405

    const val ACTION_START = "com.ifwqu.domainmail.keepalive.START"
    const val ACTION_STOP = "com.ifwqu.domainmail.keepalive.STOP"
    const val ACTION_ALARM = "com.ifwqu.domainmail.keepalive.ALARM"

    /** 15 分钟是 JobScheduler 周期任务的下限，也是"心跳"节奏。 */
    const val INTERVAL_MS = 15L * 60L * 1000L

    private const val PREFS = "dm_keepalive"
    private const val KEY_STARTS = "starts"
    private const val KEY_SILENT_AUDIO = "silent_audio"

    /** 主服务当前是否处于前台状态（由服务自己维护，避免依赖被废弃的 getRunningServices）。 */
    @Volatile
    var foreground: Boolean = false
        internal set

    /** 主服务进程是否存活（跨进程可读的静态标记，:daemon 拉活时用作参考）。 */
    @Volatile
    var processAlive: Boolean = false
        internal set

    // ---------------------------------------------------------------- 开关

    /**
     * 用标记文件而不是 SharedPreferences 记录开关：SharedPreferences 在别的进程里有缓存，
     * :daemon 读不到「用户刚关掉」这件事，会立刻把服务拉回来，很难看。
     */
    private fun offMarker(context: Context) = File(context.applicationContext.filesDir, "keepalive.off")

    fun isEnabled(context: Context): Boolean = !offMarker(context).exists()

    fun startCount(context: Context): Int = prefs(context).getInt(KEY_STARTS, 0)

    /**
     * 静音防冻结：息屏时循环播放一段 0 音量的音频。
     *
     * 这是 KeepAlivePerfect 里唯一值得学的技巧 —— 有活跃音频输出的进程会被系统标成
     * "正在播放"，MIUI 的省电策略不会把它当 cached 应用冻结。代价是有轻微 CPU 唤醒和耗电，
     * 所以做成开关，默认开（这一档是"极限"模式），不想要可以在设置页关掉。
     */
    fun silentAudioEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SILENT_AUDIO, true)

    fun setSilentAudio(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext
        prefs(ctx).edit().putBoolean(KEY_SILENT_AUDIO, enabled).apply()
        // 让主服务重新读一次开关（stop 时立即释放 MediaPlayer）
        if (isServiceRunning(ctx)) startForegroundService(ctx)
    }

    /** 幂等启动：前台服务 + 守护进程 + 周期任务 + 精确闹钟，四路一起拉起。 */
    fun start(context: Context) {
        val ctx = context.applicationContext
        try {
            offMarker(ctx).delete()
        } catch (_: Throwable) {
        }
        bumpStartCount(ctx)

        startForegroundService(ctx)

        // 守护进程：此时主服务已是前台状态，startService 不受后台限制。
        try {
            ctx.startService(Intent(ctx, KeepAliveDaemonService::class.java))
        } catch (_: Throwable) {
        }

        scheduleJob(ctx)
        scheduleAlarm(ctx)
    }

    /**
     * 开机 / 应用更新 / 收到闹钟时调用：只在用户没关掉保活时生效。
     * 开机广播是 Android 12+ 里少数允许启动前台服务的豁免场景之一，
     * 但 Android 15 又禁了 BOOT_COMPLETED 启动 dataSync 类前台服务 —— 所以这里用的是 specialUse。
     */
    fun ensureStarted(context: Context) {
        if (!isEnabled(context)) return
        start(context)
    }

    fun stop(context: Context) {
        val ctx = context.applicationContext
        try {
            offMarker(ctx).createNewFile()
        } catch (_: Throwable) {
        }
        cancelAlarm(ctx)
        cancelJob(ctx)
        try {
            ctx.stopService(Intent(ctx, KeepAliveDaemonService::class.java))
        } catch (_: Throwable) {
        }
        try {
            ctx.stopService(Intent(ctx, KeepAliveService::class.java))
        } catch (_: Throwable) {
        }
        foreground = false
        processAlive = false
    }

    fun startForegroundService(context: Context) {
        val ctx = context.applicationContext
        val intent = Intent(ctx, KeepAliveService::class.java).setAction(ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        } catch (_: Throwable) {
            // 后台启动被拒（Android 12+）：退化成普通 startService，再不行就靠闹钟 / Job 兜底。
            try {
                ctx.startService(intent)
            } catch (_: Throwable) {
                scheduleAlarm(ctx)
            }
        }
    }

    // ---------------------------------------------------------------- 状态

    fun status(context: Context): KeepAliveStatus {
        val ctx = context.applicationContext
        return KeepAliveStatus(
            enabled = isEnabled(ctx),
            running = isServiceRunning(ctx),
            foreground = foreground,
            notificationAllowed = notificationsAllowed(ctx),
            ignoreBatteryOptimization = ignoresBatteryOptimization(ctx),
            exactAlarmAllowed = canScheduleExactAlarms(ctx),
            deviceAdminActive = isDeviceAdminActive(ctx),
            accessibilityEnabled = isAccessibilityEnabled(ctx),
            startCount = startCount(ctx),
            romLabel = MiuiCompat.romLabel()
        )
    }

    fun isServiceRunning(context: Context): Boolean {
        if (processAlive) return true
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return try {
            @Suppress("DEPRECATION")
            am.getRunningServices(Int.MAX_VALUE).any {
                it.service.className == KeepAliveService::class.java.name
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun notificationsAllowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun ignoresBatteryOptimization(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return try {
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return try {
            am.canScheduleExactAlarms()
        } catch (_: Throwable) {
            false
        }
    }

    fun deviceAdminComponent(context: Context): ComponentName =
        ComponentName(context, KeepAliveDeviceAdmin::class.java)

    fun isDeviceAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return try {
            dpm.isAdminActive(deviceAdminComponent(context))
        } catch (_: Throwable) {
            false
        }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = "${context.packageName}/${KeepAliveAccessibility::class.java.name}"
        return try {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------------------------------------------------------- 闹钟 / Job

    fun scheduleAlarm(context: Context) {
        val ctx = context.applicationContext
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = System.currentTimeMillis() + INTERVAL_MS
        val pi = alarmIntent(ctx)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                // 没有精确闹钟权限：退回不精确但会唤醒的版本，节奏会漂移，但不至于完全失效。
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (_: Throwable) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (_: Throwable) {
            }
        }
    }

    fun cancelAlarm(context: Context) {
        val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return
        try {
            am.cancel(alarmIntent(context.applicationContext))
        } catch (_: Throwable) {
        }
    }

    private fun alarmIntent(context: Context): PendingIntent {
        val intent = Intent(context, KeepAliveReceiver::class.java).setAction(ACTION_ALARM)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, ALARM_RC, intent, flags)!!
    }

    fun scheduleJob(context: Context) {
        val ctx = context.applicationContext
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val component = ComponentName(ctx, KeepAliveJobService::class.java)
        val periodic = JobInfo.Builder(JOB_ID, component)
            .setPeriodic(INTERVAL_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
            .setPersisted(true)
            .build()
        try {
            js.schedule(periodic)
        } catch (_: Throwable) {
            // setPersisted 在部分设备 / 用户上不被允许，去掉持久化再排一次。
            try {
                js.schedule(
                    JobInfo.Builder(JOB_ID, component)
                        .setPeriodic(INTERVAL_MS)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                        .build()
                )
            } catch (_: Throwable) {
            }
        }
    }

    fun cancelJob(context: Context) {
        val js = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        try {
            js.cancel(JOB_ID)
        } catch (_: Throwable) {
        }
    }

    // ---------------------------------------------------------------- 通知

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后台常驻",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持收信通道常驻的静默通知"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(channel)
    }

    fun buildNotification(context: Context): Notification {
        val ctx = context.applicationContext
        val content = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentPi = PendingIntent.getActivity(ctx, 0, content, flags)
        val stopPi = PendingIntent.getBroadcast(
            ctx,
            1,
            Intent(ctx, KeepAliveReceiver::class.java).setAction(ACTION_STOP),
            flags
        )
        return NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_dm_keepalive)
            .setContentTitle("Hy4email 正在后台待命")
            .setContentText("收信通道常驻中，点按回到应用")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(contentPi)
            .addAction(0, "关闭后台常驻", stopPi)
            .build()
    }

    // ---------------------------------------------------------------- 杂项

    fun requestIgnoreBatteryOptimization(context: Context) {
        val ctx = context.applicationContext
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${ctx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            MiuiCompat.openBatteryOptimization(ctx)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bumpStartCount(context: Context) {
        val p = prefs(context)
        val next = (p.getInt(KEY_STARTS, 0) + 1).coerceAtMost(999_999)
        p.edit().putInt(KEY_STARTS, next).apply()
    }
}
