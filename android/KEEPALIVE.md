# 后台保活模块 · 小米 / Redmi HyperOS 适配

目标：Hy4email 关掉界面、锁屏、甚至被清理后，尽可能让收信通道活下来。
所有代码在 `android/app/src/main/java/com/ifwqu/domainmail/keepalive/`，Kotlin 侧，零新增依赖，不碰 Rust。

---

## 先说结论（不吹）

Android 8 以后没有"绝对不被杀"这回事，MIUI/HyperOS 又是国产 ROM 里清理最激进的之一。
这个模块做的是**把四条独立的复活链路同时铺上**，让"被清理"变成"被清理后几十秒内复活"：

| 链路 | 机制 | 触发时机 | 在 MIUI 上实际效果 |
|---|---|---|---|
| ① 前台服务 | `specialUse` 类型 + 常驻静默通知 | 用户打开 App / 开机 | **最重要**。有前台通知的进程不会被当 cached 应用冻结；但"一键清理"仍会杀 |
| ② 双进程互拉 | `:daemon` 进程 `bind` 主服务 | 主服务进程死亡瞬间 | 抢到几秒复活窗口。`BIND_AUTO_CREATE` 复活不经过 `startForegroundService`，**绕开了 Android 12+ 的后台启动限制** |
| ③ JobScheduler | `:daemon` 进程周期 Job（15 min） | 任一方死亡后最多 15 分钟 | 系统级重试，是应用被划掉后唯一"官方保证会执行"的路径 |
| ④ 精确闹钟 | `setExactAndAllowWhileIdle` 链式 15 min | Doze 中也会唤醒 | 没权限时自动降级为 `setAndAllowWhileIdle`（会漂移但会醒） |
| ⑤ 无障碍服务 | `AccessibilityService` 空实现 | 系统检测到服务断开 | **最硬**：系统自己负责重新绑定，等于给了一个杀不死的拉活点 |
| ⑥ 设备管理员 | `DeviceAdminReceiver` | 用户手动激活 | 只让"强行停止"按钮变灰，不提升优先级，属于便宜的加分项 |

**真正决定成败的是用户手动开的三个开关**：自启动、省电策略→无限制、忽略电池优化。没有这三项，
上面所有代码都只是"死得快一点的尸体"。设置页里每一项都有一键跳转按钮。

---

## 为什么用 `specialUse` 而不是 `dataSync`

Android 15（targetSdk 35）给 `dataSync` 类型的前台服务加了两条硬限制：

1. 每 24 小时累计最多运行 6 小时；
2. **禁止**从 `BOOT_COMPLETED` 接收器启动 `dataSync` 前台服务。

对一个需要长时间常驻的邮件客户端来说这两条都是致命的。`specialUse` 不受限制，
代价是上架 Google Play 需要在控制台填用途说明 —— 本项目侧载分发（Actions 出 APK），不受影响。

`AndroidManifest.xml` 里对应的是：

```xml
android:foregroundServiceType="specialUse"
<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
          android:value="Self-hosted mail client keepalive: ..." />
```

---

## 文件清单

| 文件 | 作用 |
|---|---|
| `KeepAlive.kt` | 唯一对外入口：`start` / `stop` / `ensureStarted` / `status`，以及闹钟、Job、通知、各能力检测 |
| `KeepAliveService.kt` | 主通道前台服务，`onCreate` 里升前台并拉起守护进程 |
| `KeepAliveDaemonService.kt` | `:daemon` 进程，持有到主服务的绑定；`onServiceDisconnected` 立刻 `BIND_AUTO_CREATE` 拉回 |
| `KeepAliveJobService.kt` | `:daemon` 进程的周期 Job，系统级兜底 |
| `KeepAliveReceiver.kt` | 开机 / 覆盖安装 / 插电源 / 闹钟 / 通知按钮 |
| `KeepAliveAccessibility.kt` | 空实现的无障碍服务，`onServiceConnected` 里拉活 |
| `KeepAliveDeviceAdmin.kt` | 设备管理员，只声明 `force-lock` |
| `MiuiCompat.kt` | 小米系统页跳转链（自启动 / 省电策略 / 后台弹出 / 通知 / 精确闹钟 / 无障碍 / 设备管理员） |
| `KeepAliveStatus.kt` | 状态快照 |
| `KeepAliveCard.kt` | 设置页顶部的状态面板，六项开关一键跳转 |

资源：`res/xml/keepalive_accessibility.xml`、`res/xml/keepalive_device_admin.xml`、
`res/drawable/ic_dm_keepalive.xml`（通知栏单色图标）。

接入点只有两处：`MainActivity.onCreate` 调一次 `KeepAlive.ensureStarted(this)`（幂等），
以及 `SettingsScreen` 顶部插入 `KeepAliveCard()`。

---

## 权限与用途

| 权限 | 用途 | 不给会怎样 |
|---|---|---|
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` | 前台服务必需 | 无法常驻 |
| `POST_NOTIFICATIONS` | 显示常驻通知 | 服务照跑，但通知被折叠，部分 ROM 会因此回收 |
| `RECEIVE_BOOT_COMPLETED` | 开机自启 | 重启后不会自动恢复 |
| `SCHEDULE_EXACT_ALARM` | 15 分钟精确自校准 | 降级为不精确闹钟，节奏漂移 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 申请 Doze 白名单 | 锁屏几分钟后被冻结 |
| `WAKE_LOCK` | 闹钟唤醒时短持有 | 唤醒可能拿不到 CPU |

**没有**申请：无障碍读屏权限（`canRetrieveWindowContent=false`，不读屏不注入）、
设备管理器的高危策略（只声明 `force-lock`）、`USE_EXACT_ALARM`（上架政策高风险）。

---

## 用户侧要做的 5 件事

在 App 里「设置 → 后台保活」逐项点，全部变绿即可：

1. **通知权限** → 允许
2. **忽略电池优化** → 允许
3. **自启动** → 打开 Hy4email（MIUI 必开，不开开机广播收不到）
4. **省电策略 → 无限制**（不要留在"智能限制"）
5. **无障碍守护** + **设备管理员**（兜底，可选但强烈建议）

额外一招：最近任务里把 Hy4email 卡片**下拉锁定**，一键清理会跳过它。

---

## 验证方式

```bash
# 前台服务是否在跑
adb shell dumpsys activity services com.ifwqu.domainmail | grep -E "KeepAlive|isForeground"

# 两个进程是否都在
adb shell ps -A | grep ifwqu

# Job 是否排上
adb shell dumpsys jobscheduler | grep ifwqu

# 闹钟是否排上
adb shell dumpsys alarm | grep ifwqu

# 冻不冻结（需要 root）：
adb shell dumpsys deviceidle whitelist | grep ifwqu

# 手动模拟系统杀进程，看多久复活
adb shell am kill com.ifwqu.domainmail
adb shell am force-stop com.ifwqu.domainmail   # 这一条谁都救不回来，属于预期
```

设置页那行「启动次数 N 次」是关键指标：数字持续增长说明链路在被反复拉起（也可能是异常重启，
配合 `adb logcat -s KeepAlive` 看原因）。

---

## 调参

| 位置 | 参数 | 说明 |
|---|---|---|
| `KeepAlive.INTERVAL_MS` | 15 分钟 | 同时驱动 Job 周期和闹钟间隔；JobScheduler 的下限就是 15 分钟，改小无效 |
| `KeepAlive.INTERVAL_MS` 调大 | 30~60 分钟 | 更省电，但复活延迟同比变长 |
| `KeepAlive.buildNotification` | 文案 / 是否带"关闭"按钮 | 去掉 `addAction` 可以少一个按钮 |
| `KeepAliveDaemonService.scheduleRebind` | 3000 ms | 主服务反复失败时的重试间隔 |

---

## 已知限制（诚实版）

- **`force-stop` / 一键清理 / 卸载 救不回来**。设备管理员能让"强行停止"按钮变灰，
  但 MIUI 的清理大师不认这个，属于平台级行为。
- **双进程守护在 Android 8+ 没有老版本那么神**。它抢的是复活时间窗口，不是"杀不死"。
  真正能对抗系统清理的是前台服务 + 白名单，以及无障碍这条系统重建链路。
- **无障碍服务可能被 MIUI 的"无障碍超时"关掉**，需要用户在设置里重新打开。
- **`SCHEDULE_EXACT_ALARM` 是用户可撤销权限**，撤销后自动降级，功能不崩但会漂移。
- **上架 Google Play 会被审查**：`specialUse` 前台服务、无障碍、设备管理员、电池优化白名单
  这四项都需要在控制台说明用途。本项目走 Actions 出包侧载，不受影响；将来要上架需要重新评估。
- **没有接推送**。保活只保证进程活着，App 仍然是"打开时拉取"的模式；
  要真正后台收信需要加一条轮询（Rust 侧已有 `messages` 接口）或 FCM，见下节。

---

## 想再进一步：后台轮询接哪里

保活模块只负责"活着"，不负责"干活"。要让它有实际产出，最简单的接法是在主服务里挂一个
协程循环，复用现成的 `RustBridge`：

```kotlin
// KeepAliveService.onStartCommand 里，仅示意，注意别在主线程做网络
CoroutineScope(Dispatchers.IO).launch {
    while (isActive) {
        runCatching { RustBridge.callBlocking("messages", JSONObject().put("folder", "INBOX").put("limit", 1)) }
        delay(KeepAlive.INTERVAL_MS)
    }
}
```

注意两点：
1. `RustBridge` 会把 `dm_session` 从 `filesDir` 读回来，进程重启后仍有效，不需要重新登录；
2. 401 会抛出 `DmException("unauthorized")`，此时应停掉轮询并推一条"需要重新登录"的通知，
   否则每 15 分钟撞一次墙。

这块没有默认打开，因为它会改变 App 的网络行为，等你确认节奏后再接。
