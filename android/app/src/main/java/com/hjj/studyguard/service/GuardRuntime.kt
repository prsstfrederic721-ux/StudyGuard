package com.hjj.studyguard.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.hjj.studyguard.core.AppClassifier
import com.hjj.studyguard.core.DouyinGuardEngine
import com.hjj.studyguard.core.GuardAction
import com.hjj.studyguard.core.GuardConfigStore
import com.hjj.studyguard.core.GuardSettings
import com.hjj.studyguard.core.GuardSnapshot
import com.hjj.studyguard.core.MascotMood
import com.hjj.studyguard.core.NtfyReporter
import com.hjj.studyguard.data.SystemUsageMerger
import com.hjj.studyguard.data.UsageDatabase
import com.hjj.studyguard.overlay.FloatingMascotManager
import java.lang.ref.WeakReference

/**
 * 全局轻量运行时调度中枢（单进程零 IPC 损耗）：
 * - 事件驱动：仅当「亮屏 + 前台为受监控短视频软件」时才激活 1 秒节拍器；
 * - 切离抖音或息屏时立即停止节拍器，后台 CPU 占用趋近于 0%。
 */
class GuardRuntime private constructor(context: Context) {
    val appCtx: Context = context.applicationContext
    val configStore = GuardConfigStore(appCtx)
    val db = UsageDatabase(appCtx)
    val usageMerger = SystemUsageMerger(appCtx, db)
    val floatingManager = FloatingMascotManager(appCtx, configStore)

    @Volatile
    var settings: GuardSettings = configStore.load()
        private set

    val engine = DouyinGuardEngine(settings)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tickRunning = false
    private var lastSlicesSavedAtMs = 0L
    private var lastPrunedAtMs = 0L

    @Volatile
    var isScreenOn: Boolean = true
        private set

    @Volatile
    var liveScreenStartMs: Long = 0L
        private set

    private var currentScreenUnlocks: Int = 1

    @Volatile
    var currentForegroundPkg: String = ""
        private set

    @Volatile
    var currentAppStartMs: Long = 0L
        private set

    @Volatile
    var lastContentIsStudy: Boolean = false
        private set

    @Volatile
    var lastMatchedStudyHint: String = ""
        private set

    private var accessibilityRef: WeakReference<StudyGuardAccessibilityService>? = null
    private var notificationUpdateCallback: ((String, String) -> Unit)? = null

    init {
        val now = System.currentTimeMillis()
        engine.restoreRollingSlices(configStore.loadRollingSlicesRaw(), now)
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenOn = pm?.isInteractive ?: true
        if (isScreenOn) {
            liveScreenStartMs = now
        }
        maybePruneOldData(now)
    }

    fun registerAccessibility(service: StudyGuardAccessibilityService?) {
        accessibilityRef = if (service != null) WeakReference(service) else null
        floatingManager.refreshMascotVisibility()
        refreshNotificationNow()
    }

    fun isAccessibilityAlive(): Boolean = accessibilityRef?.get() != null

    fun setNotificationUpdater(callback: ((title: String, body: String) -> Unit)?) {
        notificationUpdateCallback = callback
        refreshNotificationNow()
    }

    fun reloadSettings(newSettings: GuardSettings) {
        settings = newSettings
        configStore.save(newSettings)
        engine.updateSettings(newSettings)
        floatingManager.applySettings(newSettings)
        updateTickLoopState()
        refreshNotificationNow()
    }

    fun onScreenOn(nowMs: Long = System.currentTimeMillis()) {
        if (!isScreenOn) {
            isScreenOn = true
            liveScreenStartMs = nowMs
            currentScreenUnlocks = 1
        }
        if (currentForegroundPkg.isNotBlank() && currentAppStartMs == 0L) {
            currentAppStartMs = nowMs
        }
        floatingManager.refreshMascotVisibility()
        updateTickLoopState()
        refreshNotificationNow()
    }

    fun onUserUnlock(nowMs: Long = System.currentTimeMillis()) {
        if (!isScreenOn) {
            onScreenOn(nowMs)
        } else {
            currentScreenUnlocks++
        }
        floatingManager.refreshMascotVisibility()
    }

    fun onScreenOff(nowMs: Long = System.currentTimeMillis()) {
        if (isScreenOn) {
            isScreenOn = false
            flushLiveScreenSession(nowMs)
            flushLiveAppSession(nowMs)
            engine.onTick(nowMs, isMonitoredForeground = false, isScreenOn = false, contentIsStudy = false)
            persistRollingSlices(nowMs)
            floatingManager.updateState(MascotMood.NORMAL, "")
        }
        stopTickLoop()
    }

    fun onForegroundAppChanged(newPkg: String, nowMs: Long = System.currentTimeMillis()) {
        if (newPkg.isBlank() || AppClassifier.isSystemNoisePackage(newPkg)) return
        if (newPkg == currentForegroundPkg) return

        flushLiveAppSession(nowMs)
        currentForegroundPkg = newPkg
        currentAppStartMs = if (isScreenOn) nowMs else 0L
        lastContentIsStudy = false
        lastMatchedStudyHint = ""

        val inMonitored = isPackageMonitored(newPkg)
        val action = engine.onTick(nowMs, inMonitored, isScreenOn, lastContentIsStudy)
        handleGuardAction(action, newPkg, nowMs)
        persistRollingSlices(nowMs)
        updateMascotFromSnapshot(nowMs)
        updateTickLoopState()
        refreshNotificationNow()
    }

    fun onMonitoredContentScanned(isStudy: Boolean, matchedHint: String) {
        lastContentIsStudy = isStudy
        lastMatchedStudyHint = matchedHint
    }

    fun isPackageMonitored(pkg: String): Boolean = pkg in settings.monitoredPackages

    fun currentSnapshot(nowMs: Long = System.currentTimeMillis()): GuardSnapshot = engine.snapshot(nowMs)

    fun flushAllLiveToDb(nowMs: Long = System.currentTimeMillis()) {
        if (isScreenOn && liveScreenStartMs > 0L && nowMs > liveScreenStartMs) {
            db.insertScreenSession(liveScreenStartMs, nowMs, currentScreenUnlocks)
            liveScreenStartMs = nowMs
            currentScreenUnlocks = 0
        }
        if (isScreenOn && currentForegroundPkg.isNotBlank() && currentAppStartMs > 0L && nowMs > currentAppStartMs) {
            val lbl = usageMerger.resolveAppLabel(currentForegroundPkg)
            val cat = AppClassifier.classify(currentForegroundPkg, lbl, configStore.loadCustomCategories())
            if (currentForegroundPkg != appCtx.packageName) {
                db.insertAppSession(currentForegroundPkg, lbl, cat, currentAppStartMs, nowMs)
            }
            currentAppStartMs = nowMs
        }
        persistRollingSlices(nowMs)
    }

    private fun flushLiveScreenSession(nowMs: Long) {
        if (liveScreenStartMs > 0L && nowMs > liveScreenStartMs) {
            db.insertScreenSession(liveScreenStartMs, nowMs, currentScreenUnlocks)
        }
        liveScreenStartMs = 0L
        currentScreenUnlocks = 0
    }

    private fun flushLiveAppSession(nowMs: Long) {
        val pkg = currentForegroundPkg
        if (pkg.isNotBlank() && pkg != appCtx.packageName && currentAppStartMs > 0L && nowMs > currentAppStartMs) {
            val lbl = usageMerger.resolveAppLabel(pkg)
            val cat = AppClassifier.classify(pkg, lbl, configStore.loadCustomCategories())
            db.insertAppSession(pkg, lbl, cat, currentAppStartMs, nowMs)
        }
        currentAppStartMs = 0L
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!tickRunning) return
            val now = System.currentTimeMillis()
            val inMonitored = isScreenOn && isPackageMonitored(currentForegroundPkg)
            if (!inMonitored) {
                engine.onTick(now, false, isScreenOn, false)
                updateMascotFromSnapshot(now)
                stopTickLoop()
                return
            }

            val action = engine.onTick(now, true, true, lastContentIsStudy)
            handleGuardAction(action, currentForegroundPkg, now)
            updateMascotFromSnapshot(now)

            if (now - lastSlicesSavedAtMs >= 15_000L) {
                persistRollingSlices(now)
                refreshNotificationNow()
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private fun updateTickLoopState() {
        val shouldRun = isScreenOn && isPackageMonitored(currentForegroundPkg)
        if (shouldRun && !tickRunning) {
            tickRunning = true
            mainHandler.postDelayed(tickRunnable, 1000L)
        } else if (!shouldRun && tickRunning) {
            stopTickLoop()
        }
    }

    private fun stopTickLoop() {
        tickRunning = false
        mainHandler.removeCallbacks(tickRunnable)
    }

    private fun handleGuardAction(action: GuardAction, pkg: String, nowMs: Long) {
        when (action) {
            GuardAction.None -> Unit
            is GuardAction.ShowWarning -> {
                val tag = if (action.triggeredByRolling) "ROLLING_30M_WARN" else "WINDOW_WARN"
                db.insertGuardEvent(nowMs, tag, pkg, "${action.title} | ${action.message}")
                floatingManager.showWarningOverlay(action.title, action.message)
                NtfyReporter.reportAsync(
                    settings.ntfyEnabled,
                    settings.ntfyTopic,
                    tag,
                    "${usageMerger.resolveAppLabel(pkg)} ${action.title} (近${settings.rollingWindowMinutes}分累计 %.1f分)".format(action.rollingMinutes)
                )
            }
            is GuardAction.StartForceExit -> {
                db.insertGuardEvent(nowMs, "FORCE_EXIT", pkg, "${action.title} | ${action.message}")
                NtfyReporter.reportAsync(
                    settings.ntfyEnabled,
                    settings.ntfyTopic,
                    "FORCE_EXIT",
                    "${usageMerger.resolveAppLabel(pkg)} 触发${action.countdownSec}秒强退 (近${settings.rollingWindowMinutes}分累计 %.1f分)".format(action.rollingMinutes)
                )
                floatingManager.showForceExitOverlay(
                    title = action.title,
                    message = action.message,
                    countdownSec = action.countdownSec
                ) {
                    performGoHomeNow()
                }
            }
            is GuardAction.NotifyRecovered -> {
                db.insertGuardEvent(nowMs, "STUDY_PASS", pkg, action.message)
            }
        }
    }

    private fun performGoHomeNow() {
        val now = System.currentTimeMillis()
        engine.resetAfterForceExitCompleted(now)
        persistRollingSlices(now)
        val svc = accessibilityRef?.get()
        if (svc != null) {
            svc.performGoHome()
        } else {
            val home = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appCtx.startActivity(home) }
        }
        updateMascotFromSnapshot(now)
        refreshNotificationNow()
    }

    private fun updateMascotFromSnapshot(nowMs: Long) {
        val snap = engine.snapshot(nowMs)
        val badge = if (snap.inMonitoredApp) {
            val m = snap.rollingTotalMs / 60_000L
            val limit = settings.rollingLimitMinutes
            when {
                snap.phase == com.hjj.studyguard.core.GuardPhase.FORCE_EXIT_COUNTDOWN -> "快退出"
                snap.phase == com.hjj.studyguard.core.GuardPhase.ROLLING_TRIGGERED_CHECK -> "超额 ${m}/${limit}m"
                snap.phase == com.hjj.studyguard.core.GuardPhase.CHECKING_WINDOW -> "检测 ${m}/${limit}m"
                else -> "${m}/${limit}m"
            }
        } else {
            ""
        }
        floatingManager.updateState(snap.mood, badge)
    }

    private fun persistRollingSlices(nowMs: Long) {
        lastSlicesSavedAtMs = nowMs
        configStore.saveRollingSlicesRaw(engine.serializeRollingSlices(nowMs))
        maybePruneOldData(nowMs)
    }

    private fun maybePruneOldData(nowMs: Long) {
        if (nowMs - lastPrunedAtMs >= 12 * 3_600_000L) {
            lastPrunedAtMs = nowMs
            runCatching { db.pruneOldData(nowMs) }
        }
    }

    fun refreshNotificationNow() {
        val cb = notificationUpdateCallback ?: return
        val now = System.currentTimeMillis()
        val snap = engine.snapshot(now)
        val rollMin = snap.rollingTotalMs / 60_000L
        val title = if (isAccessibilityAlive()) {
            "学习监督 · 时洄守护中"
        } else {
            "学习监督 · 请开启无障碍服务"
        }
        val body = "近${settings.rollingWindowMinutes}分抖音 ${rollMin}/${settings.rollingLimitMinutes}分 · ${snap.statusText}"
        cb.invoke(title, body)
    }

    companion object {
        @Volatile
        private var instance: GuardRuntime? = null

        fun get(context: Context): GuardRuntime {
            return instance ?: synchronized(this) {
                instance ?: GuardRuntime(context).also { instance = it }
            }
        }
    }
}
