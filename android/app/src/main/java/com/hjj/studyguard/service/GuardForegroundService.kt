package com.hjj.studyguard.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.hjj.studyguard.R
import com.hjj.studyguard.ui.MainActivity

/**
 * 极轻量常驻前台守护服务：
 * - 监听系统亮屏 / 息屏 / 解锁广播，精准记录手机开屏时长（零轮询）；
 * - 维护悬浮 Q 版「时洄」形象；
 * - 开机自启后第一时间拉起守护与静默状态通知。
 */
class GuardForegroundService : Service() {

    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val rt = GuardRuntime.get(this@GuardForegroundService)
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> rt.onScreenOn()
                Intent.ACTION_USER_PRESENT -> rt.onUserUnlock()
                Intent.ACTION_SCREEN_OFF -> rt.onScreenOff()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notif = buildNotification("学习监督 · 时洄守护中", "正在后台轻量统计开屏与应用时长")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        registerScreenReceiver()
        val rt = GuardRuntime.get(this)
        rt.setNotificationUpdater { title, body ->
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(title, body))
        }
        rt.floatingManager.refreshMascotVisibility()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rt = GuardRuntime.get(this)
        if (intent?.action == ACTION_RESTORE_MASCOT) {
            rt.floatingManager.cancelTemporaryHideAndShow()
        } else {
            rt.floatingManager.refreshMascotVisibility()
        }
        rt.refreshNotificationNow()
        return START_STICKY
    }

    override fun onDestroy() {
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        val rt = GuardRuntime.get(this)
        rt.flushAllLiveToDb()
        rt.setNotificationUpdater(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "学习监督常驻守护",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示学习监督实时状态与抖音半小时额度，保障后台稳定运行"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val restoreIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, GuardForegroundService::class.java).setAction(ACTION_RESTORE_MASCOT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val restoreAction = Notification.Action.Builder(
            null as android.graphics.drawable.Icon?,
            "恢复悬浮时洄",
            restoreIntent
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(restoreAction)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "study_guard_daemon_v3"
        private const val NOTIF_ID = 3001
        const val ACTION_RESTORE_MASCOT = "com.hjj.studyguard.ACTION_RESTORE_MASCOT"

        fun ensureRunning(context: Context) {
            val intent = Intent(context.applicationContext, GuardForegroundService::class.java)
            runCatching {
                context.applicationContext.startForegroundService(intent)
            }
        }
    }
}
