package com.ifwqu.domainmail.keepalive

/** 保活各项能力的快照，给设置页 / 日志用。 */
data class KeepAliveStatus(
    val enabled: Boolean,
    val running: Boolean,
    val foreground: Boolean,
    val notificationAllowed: Boolean,
    val ignoreBatteryOptimization: Boolean,
    val exactAlarmAllowed: Boolean,
    val deviceAdminActive: Boolean,
    val accessibilityEnabled: Boolean,
    val startCount: Int,
    val romLabel: String
) {
    /** 主链路是否完整：服务在跑 + 通知没被关 + 省电策略已放开。 */
    val coreReady: Boolean
        get() = enabled && running && notificationAllowed && ignoreBatteryOptimization

    /** 兜底链路还差几项（自启动 / 精确闹钟 / 无障碍 / 设备管理员里没开的数量）。 */
    val missingBackstops: Int
        get() = listOf(
            exactAlarmAllowed,
            accessibilityEnabled,
            deviceAdminActive
        ).count { !it }
}
