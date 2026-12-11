package com.ifwqu.domainmail.keepalive

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 小米 / Redmi / POCO 的系统设置页跳转。
 *
 * 为什么必须手动跳：MIUI 的自启动、省电策略、后台弹出界面都在 com.miui.securitycenter 里，
 * 没有公开 API 也没有标准 ACTION，只能按 ComponentName 硬碰。HyperOS 换过几轮 Activity 名，
 * 所以每个入口都按「候选链 + 兜底应用详情页」实现：宁可在详情页让用户自己点进去，也不能什么都不发生。
 *
 * 显式 ComponentName 启动不受 Android 11 的 package visibility 限制，因此这里不做
 * resolveActivity 预检（那种预检在 queries 未声明时反而会误判成"不可用"），直接 try 然后捕获。
 */
object MiuiCompat {

    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val POWER_KEEPER = "com.miui.powerkeeper"

    private object SysProps {
        private val getter: java.lang.reflect.Method? = try {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        } catch (_: Throwable) {
            null
        }

        fun get(key: String): String = try {
            (getter?.invoke(null, key) as? String).orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    fun isMiuiFamily(): Boolean {
        val brand = Build.MANUFACTURER.orEmpty() + " " + Build.BRAND.orEmpty()
        if (brand.contains("Xiaomi", true) || brand.contains("Redmi", true) || brand.contains("POCO", true)) {
            return true
        }
        return SysProps.get("ro.miui.ui.version.name").isNotEmpty() ||
            SysProps.get("ro.mi.os.version.name").isNotEmpty()
    }

    /** 例如 "Redmi · MIUI 14.0 · Android 13"，设置页直接显示，省得用户自己找机型。 */
    fun romLabel(): String {
        val maker = Build.MANUFACTURER.orEmpty().ifBlank { Build.BRAND.orEmpty() }
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val hyperOs = SysProps.get("ro.mi.os.version.name")
        val miui = SysProps.get("ro.miui.ui.version.name")
        val osName = when {
            hyperOs.isNotEmpty() -> "HyperOS ${prettyVersion(hyperOs)}"
            miui.isNotEmpty() -> "MIUI ${prettyVersion(miui)}"
            else -> "Android ${Build.VERSION.RELEASE}"
        }
        return "$maker · $osName · Android ${Build.VERSION.RELEASE}"
    }

    /**
     * MIUI 的版本号是压扁的数字：V140 表示 14.0，V125 表示 12.5，V14 表示 14。
     * 直接显示 "MIUI V140" 用户看不懂，所以拆回常规版本号。
     */
    private fun prettyVersion(raw: String): String {
        val digits = raw.trim().removePrefix("V").removePrefix("v")
        if (digits.length < 2 || digits.any { !it.isDigit() }) return raw.trim()
        // V14 → 14；V140 → 14.0；V125 → 12.5（主版本两位，第三位是次版本）
        return if (digits.length == 2) digits else "${digits.substring(0, 2)}.${digits.substring(2)}"
    }

    /**
     * 自启动管理。这是 MIUI 上最关键的一项：不开它，开机广播根本收不到，服务起不来。
     */
    fun openAutoStart(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = listOf(
            explicit(SECURITY_CENTER, "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            explicit(SECURITY_CENTER, "com.miui.permcenter.autostart.AutoStartDetailActivity")
                .putExtra("extra_pkgname", pkg),
            explicit("com.miui.securityadd", "com.miui.securityadd.antispam.ui.activity.AutoStartManagementActivity")
        )
        if (fire(context, candidates)) return true
        return openAppDetails(context)
    }

    /**
     * 省电策略 → 应用 → 无限制。MIUI 默认会把邮件类应用判成"智能限制"，锁屏 5 分钟后直接杀。
     */
    fun openBatterySaverPolicy(context: Context): Boolean {
        val pkg = context.packageName
        val label = appLabel(context)
        val candidates = listOf(
            explicit(POWER_KEEPER, "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                .putExtra("package_name", pkg)
                .putExtra("package_label", label),
            explicit(SECURITY_CENTER, "com.miui.powercenter.PowerSettings"),
            explicit(SECURITY_CENTER, "com.miui.powercenter.PowerCenterActivity"),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        )
        return fire(context, candidates)
    }

    /** HyperOS 的"后台弹出界面"权限，不开的话从后台拉起 Activity 会被拦。 */
    fun openBackgroundPopup(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = listOf(
            explicit(SECURITY_CENTER, "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", pkg),
            explicit(SECURITY_CENTER, "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
                .putExtra("extra_pkgname", pkg)
        )
        if (fire(context, candidates)) return true
        return openAppDetails(context)
    }

    fun openNotificationSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        if (fire(context, listOf(intent))) return true
        return openAppDetails(context)
    }

    fun openBatteryOptimization(context: Context): Boolean {
        val list = buildList {
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            add(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:${context.packageName}"))
            )
        }
        return fire(context, list)
    }

    fun openExactAlarm(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            .setData(Uri.parse("package:${context.packageName}"))
        return fire(context, listOf(intent))
    }

    fun openAccessibility(context: Context): Boolean =
        fire(context, listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))

    fun openDeviceAdmin(context: Context): Boolean {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, KeepAlive.deviceAdminComponent(context))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "启用后「强行停止」按钮会失效，降低应用被手动清理的概率。不涉及任何数据权限。"
            )
        return fire(context, listOf(intent))
    }

    fun openAppDetails(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
        return fire(context, listOf(intent))
    }

    /** 一次只放行一个候选，避免用户看到连续几个页面乱跳。 */
    private fun fire(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            if (tryStart(context, intent)) return true
        }
        return false
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun explicit(pkg: String, cls: String): Intent =
        Intent().setComponent(ComponentName(pkg, cls))

    private fun appLabel(context: Context): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(context.packageName, 0)).toString()
    } catch (_: Throwable) {
        "Hy4email"
    }
}
