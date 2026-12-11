package com.ifwqu.domainmail

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ifwqu.domainmail.keepalive.KeepAlive
import com.ifwqu.domainmail.ui.DomainMailApp

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // 拒绝了也不影响前台服务运行，只是通知在"静默"分组里不可见；
            // 拿到权限后重新走一遍 start，让通知立刻显示出来。
            if (granted) KeepAlive.start(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DomainMailApp()
        }

        // 冷启动即拉起保活链路（幂等）：前台服务 + 守护进程 + 周期 Job + 精确闹钟。
        KeepAlive.ensureStarted(this)
        askNotificationPermissionIfNeeded()
    }

    private fun askNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
