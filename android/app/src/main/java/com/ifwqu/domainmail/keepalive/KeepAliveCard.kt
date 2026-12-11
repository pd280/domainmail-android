package com.ifwqu.domainmail.keepalive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ifwqu.domainmail.ui.DmCard
import com.ifwqu.domainmail.ui.DmSectionTitle
import com.ifwqu.domainmail.ui.dm
import kotlinx.coroutines.delay

private val OkGreen = Color(0xFF22C34D)

/**
 * 设置页里的保活面板：把"现在到底有没有被系统盯着杀"这件事说明白，
 * 每一项都能一键跳到对应的系统开关（MIUI / HyperOS 的页面都在 com.miui.securitycenter 里）。
 *
 * 状态每 1.5 秒重采样一次，用户从系统设置页按返回时不用手动刷新。
 */
@Composable
fun KeepAliveCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val palette = dm()
    var status by remember { mutableStateOf(KeepAlive.status(ctx)) }
    var silentAudio by remember { mutableStateOf(KeepAlive.silentAudioEnabled(ctx)) }

    LaunchedEffect(Unit) {
        while (true) {
            status = KeepAlive.status(ctx)
            delay(1500)
        }
    }

    DmCard(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "后台保活",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.ink
                    )
                    Text(
                        status.romLabel,
                        fontSize = 11.sp,
                        color = palette.muted2
                    )
                }
                Text(
                    when {
                        status.running && status.foreground -> "常驻中"
                        status.running -> "降级运行"
                        else -> "未驻留"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        status.running && status.foreground -> OkGreen
                        status.running -> palette.star
                        else -> palette.danger
                    }
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "小米 / HyperOS 默认会在锁屏几分钟后冻结后台应用。下面每一项对应一个系统开关，" +
                    "开得越多被清理的概率越低；只开「通知 + 电池优化」也能跑，但撑不过深度清理。",
                fontSize = 11.sp,
                color = palette.muted,
                lineHeight = 16.sp
            )

            Spacer(Modifier.height(8.dp))
            DmSectionTitle("必需")
            CapRow(
                title = "通知权限",
                detail = "前台服务的常驻通知，关掉后服务容易被折叠回收",
                ok = status.notificationAllowed,
                onOpen = { MiuiCompat.openNotificationSettings(ctx) }
            )
            CapRow(
                title = "忽略电池优化",
                detail = "系统 Doze 白名单，锁屏后不再冻结网络与闹钟",
                ok = status.ignoreBatteryOptimization,
                onOpen = { KeepAlive.requestIgnoreBatteryOptimization(ctx) }
            )
            CapRow(
                title = "自启动",
                detail = "MIUI 必开。不开的话开机广播收不到，服务起不来（无法自动检测）",
                ok = null,
                onOpen = { MiuiCompat.openAutoStart(ctx) }
            )
            CapRow(
                title = "省电策略 → 无限制",
                detail = "在省电策略里把 Hy4email 从「智能限制」改成「无限制」",
                ok = null,
                onOpen = { MiuiCompat.openBatterySaverPolicy(ctx) }
            )

            Spacer(Modifier.height(6.dp))
            DmSectionTitle("兜底链路")
            SwitchRow(
                title = "静音防冻结",
                detail = "息屏时循环播放 0 音量音频；正在播放的进程不会被 MIUI 省电策略冻结（略耗电）",
                checked = silentAudio,
                onCheckedChange = {
                    silentAudio = it
                    KeepAlive.setSilentAudio(ctx, it)
                }
            )
            CapRow(
                title = "精确闹钟",
                detail = "每 15 分钟自我校准一次；没有它节奏会漂移，但仍会唤醒",
                ok = status.exactAlarmAllowed,
                onOpen = { MiuiCompat.openExactAlarm(ctx) }
            )
            CapRow(
                title = "无障碍守护",
                detail = "进程被清理后由系统重新绑定，是复活链路里最硬的一条",
                ok = status.accessibilityEnabled,
                onOpen = { MiuiCompat.openAccessibility(ctx) }
            )
            CapRow(
                title = "设备管理员",
                detail = "让「强行停止」按钮失效；不涉及任何数据权限",
                ok = status.deviceAdminActive,
                onOpen = { MiuiCompat.openDeviceAdmin(ctx) }
            )

            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (status.enabled) {
                    OutlinedButton(
                        onClick = { KeepAlive.stop(ctx) },
                        modifier = Modifier.weight(1f)
                    ) { Text("关闭后台常驻", fontSize = 13.sp, color = palette.danger) }
                } else {
                    Button(
                        onClick = { KeepAlive.start(ctx) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.blue),
                        modifier = Modifier.weight(1f)
                    ) { Text("开启后台常驻", fontSize = 13.sp) }
                }
                OutlinedButton(
                    onClick = { MiuiCompat.openBackgroundPopup(ctx) },
                    modifier = Modifier.weight(1f)
                ) { Text("后台弹出界面", fontSize = 13.sp) }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "额外一招：最近任务里把 Hy4email 卡片下拉锁定，MIUI 的一键清理会跳过它。" +
                    "启动次数 ${status.startCount} 次，数字持续增长说明链路在被反复拉起。",
                fontSize = 11.sp,
                color = palette.muted2,
                lineHeight = 16.sp
            )
        }
    }
}

/**
 * 一行能力状态。ok = null 表示系统没有公开接口可以检测，只能引导用户自己去看。
 */
@Composable
private fun CapRow(
    title: String,
    detail: String,
    ok: Boolean?,
    onOpen: () -> Unit
) {
    val palette = dm()
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.ink)
            Text(detail, fontSize = 11.sp, color = palette.muted, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(8.dp))
        when (ok) {
            true -> Text(
                "已开启",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = OkGreen
            )
            else -> TextButton(
                onClick = onOpen,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    if (ok == null) "去设置" else "去开启",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.blue
                )
            }
        }
    }
}

/** 带开关的一行（用于"静音防冻结"这种纯本地开关）。 */
@Composable
private fun SwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = dm()
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.ink)
            Text(detail, fontSize = 11.sp, color = palette.muted, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
