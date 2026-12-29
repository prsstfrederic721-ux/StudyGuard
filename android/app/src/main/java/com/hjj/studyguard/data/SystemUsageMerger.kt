package com.hjj.studyguard.data

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import com.hjj.studyguard.core.AppCategory
import com.hjj.studyguard.core.AppClassifier
import com.hjj.studyguard.core.DayPortrait
import com.hjj.studyguard.core.PortraitAnalyzer
import com.hjj.studyguard.core.ScreenSessionRecord
import com.hjj.studyguard.core.TimeRangeSession

/**
 * 双引擎使用数据融合器：
 * 1. 当已授权「使用情况访问权限」时，通过 Android 系统级 UsageStatsManager.queryEvents()
 *    精确还原全天/近7天各应用前台使用时长与屏幕亮息屏时长（即使装软件前或重启前的数据也能完整展示）；
 * 2. 同时与本地 SQLite 实时无障碍/亮屏记录融合，择优去重，确保开屏时长、解锁次数和当前进行中会话零遗漏。
 */
class SystemUsageMerger(
    private val context: Context,
    private val db: UsageDatabase
) {
    private val labelCache = HashMap<String, String>()

    fun resolveAppLabel(pkg: String): String {
        labelCache[pkg]?.let { return it }
        val pm = context.packageManager
        val label = try {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        } catch (_: Throwable) {
            pkg
        }
        if (labelCache.size < 256) {
            labelCache[pkg] = label
        }
        return label
    }

    fun buildDayPortrait(
        daysAgo: Int,
        customCategories: Map<String, AppCategory>,
        sleepTargetHour: Int,
        sleepTargetMin: Int,
        liveScreenStartMs: Long = 0L,
        liveAppPkg: String = "",
        liveAppStartMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): DayPortrait {
        val (dayStart, dayEnd) = PortraitAnalyzer.dayBounds(daysAgo, nowMs)

        // 1. 本地 SQLite 记录 + 当前实时进行中会话
        val localScreens = db.queryScreenSessions(dayStart, dayEnd).toMutableList()
        if (daysAgo == 0 && liveScreenStartMs in 1L until nowMs) {
            localScreens.add(ScreenSessionRecord(liveScreenStartMs, nowMs, 1))
        }
        val localApps = db.queryAppSessions(dayStart, dayEnd, customCategories).toMutableList()
        if (daysAgo == 0 && liveAppPkg.isNotBlank() && liveAppStartMs in 1L until nowMs) {
            val lbl = resolveAppLabel(liveAppPkg)
            localApps.add(
                TimeRangeSession(
                    startMs = liveAppStartMs,
                    endMs = nowMs,
                    pkg = liveAppPkg,
                    label = lbl,
                    category = AppClassifier.classify(liveAppPkg, lbl, customCategories)
                )
            )
        }

        // 2. 系统 UsageStatsManager 事件级回溯（若已授权）
        var chosenScreens: List<ScreenSessionRecord> = localScreens
        var chosenApps: List<TimeRangeSession> = localApps

        if (PermissionHelper.hasUsageStatsPermission(context)) {
            val sysResult = querySystemEvents(dayStart, dayEnd, customCategories)
            val sysAppTotal = sysResult.appSessions.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
            val localAppTotal = localApps.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
            if (sysAppTotal > localAppTotal) {
                chosenApps = sysResult.appSessions
            }

            val sysScreenTotal = sysResult.screenSessions.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
            val localScreenTotal = localScreens.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
            if (sysScreenTotal > localScreenTotal) {
                chosenScreens = sysResult.screenSessions
            }
        }

        return PortraitAnalyzer.analyzeDay(
            dayStartMs = dayStart,
            dayEndMs = dayEnd,
            screenSessions = chosenScreens,
            appSessions = chosenApps,
            sleepTargetHour = sleepTargetHour,
            sleepTargetMin = sleepTargetMin
        )
    }

    fun buildMultiDaySummary(
        days: Int,
        customCategories: Map<String, AppCategory>,
        sleepTargetHour: Int,
        sleepTargetMin: Int,
        liveScreenStartMs: Long,
        liveAppPkg: String,
        liveAppStartMs: Long
    ): List<DayPortrait> {
        val list = ArrayList<DayPortrait>(days)
        val now = System.currentTimeMillis()
        for (d in (days - 1) downTo 0) {
            list.add(
                buildDayPortrait(
                    daysAgo = d,
                    customCategories = customCategories,
                    sleepTargetHour = sleepTargetHour,
                    sleepTargetMin = sleepTargetMin,
                    liveScreenStartMs = if (d == 0) liveScreenStartMs else 0L,
                    liveAppPkg = if (d == 0) liveAppPkg else "",
                    liveAppStartMs = if (d == 0) liveAppStartMs else 0L,
                    nowMs = now
                )
            )
        }
        return list
    }

    private data class SystemEventsResult(
        val screenSessions: List<ScreenSessionRecord>,
        val appSessions: List<TimeRangeSession>
    )

    private fun querySystemEvents(
        rangeStartMs: Long,
        rangeEndMs: Long,
        customCategories: Map<String, AppCategory>
    ): SystemEventsResult {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return SystemEventsResult(emptyList(), emptyList())

        // 向前多查 2 小时以捕捉跨零点/跨时段开始的事件
        val queryStart = (rangeStartMs - 2 * 3_600_000L).coerceAtLeast(0L)
        val events = try {
            usm.queryEvents(queryStart, rangeEndMs)
        } catch (_: Throwable) {
            return SystemEventsResult(emptyList(), emptyList())
        }

        val screenSessions = ArrayList<ScreenSessionRecord>()
        val appSessions = ArrayList<TimeRangeSession>()

        var screenStart = -1L
        var activePkg: String? = null
        var activeStart = -1L
        var unlockAcc = 0

        val ev = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val ts = ev.timeStamp
            val pkg = ev.packageName ?: ""
            when (ev.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> {
                    if (screenStart < 0L) {
                        screenStart = ts
                        unlockAcc = 1
                    }
                }
                UsageEvents.Event.KEYGUARD_HIDDEN -> {
                    if (screenStart < 0L) {
                        screenStart = ts
                    }
                    unlockAcc++
                }
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    if (screenStart > 0L && ts > screenStart) {
                        val a = maxOf(screenStart, rangeStartMs)
                        val b = minOf(ts, rangeEndMs)
                        if (b > a) {
                            screenSessions.add(ScreenSessionRecord(a, b, unlockAcc.coerceAtLeast(1)))
                        }
                    }
                    screenStart = -1L
                    unlockAcc = 0
                    // 息屏时同步截断当前前台应用会话，避免把息屏时间算进前台使用
                    if (activePkg != null && activeStart > 0L && ts > activeStart) {
                        appendAppSeg(appSessions, activePkg!!, activeStart, ts, rangeStartMs, rangeEndMs, customCategories)
                    }
                    activePkg = null
                    activeStart = -1L
                }
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (AppClassifier.isSystemNoisePackage(pkg)) continue
                    if (activePkg != null && activePkg != pkg && activeStart > 0L && ts > activeStart) {
                        appendAppSeg(appSessions, activePkg!!, activeStart, ts, rangeStartMs, rangeEndMs, customCategories)
                    }
                    if (activePkg != pkg) {
                        activePkg = pkg
                        activeStart = ts
                    }
                    if (screenStart < 0L) {
                        screenStart = ts
                        unlockAcc = 1
                    }
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    if (activePkg == pkg && activeStart > 0L && ts > activeStart) {
                        appendAppSeg(appSessions, pkg, activeStart, ts, rangeStartMs, rangeEndMs, customCategories)
                        activePkg = null
                        activeStart = -1L
                    }
                }
            }
        }

        // 收尾仍在进行的亮屏与前台应用
        if (screenStart > 0L && rangeEndMs > screenStart) {
            val a = maxOf(screenStart, rangeStartMs)
            if (rangeEndMs > a) {
                screenSessions.add(ScreenSessionRecord(a, rangeEndMs, unlockAcc.coerceAtLeast(1)))
            }
        }
        if (activePkg != null && activeStart > 0L && rangeEndMs > activeStart) {
            appendAppSeg(appSessions, activePkg!!, activeStart, rangeEndMs, rangeStartMs, rangeEndMs, customCategories)
        }

        return SystemEventsResult(screenSessions, appSessions)
    }

    private fun appendAppSeg(
        out: MutableList<TimeRangeSession>,
        pkg: String,
        startMs: Long,
        endMs: Long,
        rangeStartMs: Long,
        rangeEndMs: Long,
        customCategories: Map<String, AppCategory>
    ) {
        if (pkg == context.packageName) return
        val a = maxOf(startMs, rangeStartMs)
        val b = minOf(endMs, rangeEndMs)
        // 丢弃异常超长单段（> 6 小时通常为丢失 PAUSED 事件）
        if (b <= a || (b - a) < 1000L || (b - a) > 6 * 3_600_000L) return
        val label = resolveAppLabel(pkg)
        val cat = AppClassifier.classify(pkg, label, customCategories)
        out.add(TimeRangeSession(a, b, pkg, label, cat))
    }
}
