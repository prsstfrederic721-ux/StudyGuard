package com.hjj.studyguard.core

/**
 * 纯 Kotlin 核心监督状态机（零 Android 框架依赖，100% 支持 JUnit 单元测试）。
 *
 * 完整继承 v2.1 规则，并新增 v3.0「半小时滑动窗口防卡 5 分钟空隙」机制：
 * 1. v2.1 连续规则：
 *    - 20 分钟自由期 → 进入 5 分钟内容检测窗口（读取底部 65%–91% 文案区分学习/非学习）。
 *    - 5 分钟窗口结算：刷非学习视频 > 学习的一半（即 leisure > study * 0.5）判超标。
 *      · 第 1 次超标：温和警告，继续下一轮 5 分钟检测；
 *      · 连续第 2 次超标：10 秒倒计时强制回桌面；
 *      · 认真学习达标：清空警告计数，继续循环检测。
 *    - 强退后 5 分钟内重进：跳过自由期直接进入 5 分钟检测；离开满 5 分钟重置连续计时。
 * 2. v3.0 半小时防卡空隙规则：
 *    - 始终维护最近 rollingWindowMinutes（默认 30 分钟）内的抖音累计片段（跨离开/重启持久化，
 *      离开 5 分钟不会清零！）。
 *    - 只要最近 30 分钟内累计抖音时长 >= rollingLimitMinutes（默认 15 分钟）：
 *      · 无论当前是否处于 20 分钟自由期，立即终止自由期并触发监督检测（ROLLING_TRIGGERED_CHECK）！
 *      · 立刻发出防卡空隙提醒（或开启“严格直退”且非学习满 15 分钟时直接进入 10 秒强退）；
 *      · 若随后 5 分钟窗口内仍以非学习视频为主，直接触发 10 秒强退（不再宽容二次）！
 *      · 即使退出满 5 分钟重进，只要 30 分钟内累计仍 >= 15 分钟，依旧没有自由期、立刻检测。
 */
enum class GuardPhase {
    IDLE,
    FREE_PERIOD,
    CHECKING_WINDOW,
    ROLLING_TRIGGERED_CHECK,
    FORCE_EXIT_COUNTDOWN
}

enum class MascotMood {
    NORMAL,
    WARN,
    STRICT
}

data class RollingSlice(
    val startMs: Long,
    var endMs: Long,
    val isStudy: Boolean
)

sealed class GuardAction {
    data object None : GuardAction()
    data class ShowWarning(
        val title: String,
        val message: String,
        val rollingMinutes: Double,
        val triggeredByRolling: Boolean
    ) : GuardAction()

    data class StartForceExit(
        val title: String,
        val message: String,
        val countdownSec: Int,
        val rollingMinutes: Double
    ) : GuardAction()

    data class NotifyRecovered(val message: String) : GuardAction()
}

data class GuardSnapshot(
    val phase: GuardPhase,
    val mood: MascotMood,
    val inMonitoredApp: Boolean,
    val continuousMs: Long,
    val rollingTotalMs: Long,
    val rollingLeisureMs: Long,
    val rollingWindowMs: Long,
    val rollingLimitMs: Long,
    val checkWindowElapsedMs: Long,
    val checkStudySamples: Int,
    val checkLeisureSamples: Int,
    val warningCount: Int,
    val statusText: String
)

class DouyinGuardEngine(
    private var settings: GuardSettings = GuardSettings()
) {
    private val rollingSlices = ArrayDeque<RollingSlice>()

    private var phase: GuardPhase = GuardPhase.IDLE
    private var inMonitoredApp: Boolean = false
    private var lastTickMs: Long = 0L
    private var leftAtMs: Long = 0L
    private var forceExitAtMs: Long = 0L

    private var continuousMs: Long = 0L
    private var checkWindowElapsedMs: Long = 0L
    private var checkStudySamples: Int = 0
    private var checkLeisureSamples: Int = 0
    private var warningCount: Int = 0
    private var rollingWarnNotifiedAtMs: Long = 0L
    private var lastRollingBreachActive: Boolean = false
    private var lastStatusText: String = "专注待命中"

    fun updateSettings(newSettings: GuardSettings) {
        this.settings = newSettings
    }

    /**
     * 轻量序列化最近 30 分钟切片，防止重启或杀进程清空防卡空隙记录。
     * 格式：startMs,endMs,0/1;...
     */
    fun serializeRollingSlices(nowMs: Long): String {
        pruneRolling(nowMs)
        if (rollingSlices.isEmpty()) return ""
        return rollingSlices.joinToString(";") { s ->
            "${s.startMs},${s.endMs},${if (s.isStudy) 1 else 0}"
        }
    }

    fun restoreRollingSlices(raw: String, nowMs: Long) {
        rollingSlices.clear()
        if (raw.isBlank()) return
        for (item in raw.split(";")) {
            val parts = item.split(",")
            if (parts.size == 3) {
                val start = parts[0].toLongOrNull() ?: continue
                val end = parts[1].toLongOrNull() ?: continue
                val study = parts[2] == "1"
                if (end > start && end <= nowMs + 60_000L) {
                    rollingSlices.addLast(RollingSlice(start, end, study))
                }
            }
        }
        pruneRolling(nowMs)
    }

    fun resetAfterForceExitCompleted(nowMs: Long) {
        forceExitAtMs = nowMs
        inMonitoredApp = false
        leftAtMs = nowMs
        phase = GuardPhase.IDLE
        checkWindowElapsedMs = 0L
        checkStudySamples = 0
        checkLeisureSamples = 0
        // 保留 warningCount 与 rollingSlices：5 分钟内重进或半小时额度仍超标时立刻继续监管
        lastStatusText = "已回桌面，先休息或切回学习"
    }

    fun onTick(
        nowMs: Long,
        isMonitoredForeground: Boolean,
        isScreenOn: Boolean,
        contentIsStudy: Boolean
    ): GuardAction {
        pruneRolling(nowMs)

        val activeNow = isScreenOn && isMonitoredForeground
        val freeMs = settings.freePeriodMinutes * 60_000L
        val checkMs = settings.checkWindowMinutes * 60_000L
        val resetLeaveMs = settings.resetLeaveMinutes * 60_000L
        val rollingLimitMs = settings.rollingLimitMinutes * 60_000L

        if (!activeNow) {
            if (inMonitoredApp) {
                inMonitoredApp = false
                leftAtMs = nowMs
            }
            // 离开满 resetLeaveMinutes（默认 5 分钟）重置单次连续会话计时（但绝不清零 30 分钟滑动窗口！）
            if (leftAtMs > 0L && (nowMs - leftAtMs) >= resetLeaveMs) {
                continuousMs = 0L
                checkWindowElapsedMs = 0L
                checkStudySamples = 0
                checkLeisureSamples = 0
                // 若半小时累计也已低于阈值，才清空警告次数
                if (rollingTotalMs(nowMs) < rollingLimitMs) {
                    warningCount = 0
                    lastRollingBreachActive = false
                }
            }
            if (phase != GuardPhase.FORCE_EXIT_COUNTDOWN) {
                phase = GuardPhase.IDLE
            }
            lastTickMs = nowMs
            lastStatusText = buildIdleStatus(nowMs)
            return GuardAction.None
        }

        // 计算本次有效增量（避免休眠或挂起带来超大跳变）
        val rawDt = if (lastTickMs > 0L && inMonitoredApp) (nowMs - lastTickMs) else 0L
        val dt = rawDt.coerceIn(0L, 15_000L)
        lastTickMs = nowMs

        // 刚切入监控应用
        if (!inMonitoredApp) {
            inMonitoredApp = true
            val awayDuration = if (leftAtMs > 0L) (nowMs - leftAtMs) else Long.MAX_VALUE
            val withinForcePenalty = forceExitAtMs > 0L && (nowMs - forceExitAtMs) < resetLeaveMs
            if (awayDuration >= resetLeaveMs && !withinForcePenalty) {
                continuousMs = 0L
                checkWindowElapsedMs = 0L
                checkStudySamples = 0
                checkLeisureSamples = 0
            }

            // 决定进入后的初始阶段：
            // 1) 强退后 5 分钟内重进 → 跳过自由期直接检测
            // 2) 半小时滑动累计已达上限 → 跳过自由期直接检测（防卡 5 分钟空隙！）
            // 3) 连续计时已满自由期 → 直接检测
            // 4) 否则进入自由期
            val rollTotal = rollingTotalMs(nowMs)
            phase = when {
                withinForcePenalty -> {
                    startCheckWindow(GuardPhase.CHECKING_WINDOW)
                    lastStatusText = "强退后 5 分钟内重进，直接监督检测"
                    GuardPhase.CHECKING_WINDOW
                }
                settings.rollingEnabled && rollTotal >= rollingLimitMs -> {
                    startCheckWindow(GuardPhase.ROLLING_TRIGGERED_CHECK)
                    lastStatusText = "半小时内已达 ${formatMin(rollTotal)}，直接进入检测"
                    GuardPhase.ROLLING_TRIGGERED_CHECK
                }
                continuousMs >= freeMs -> {
                    if (phase != GuardPhase.CHECKING_WINDOW && phase != GuardPhase.ROLLING_TRIGGERED_CHECK) {
                        startCheckWindow(GuardPhase.CHECKING_WINDOW)
                    }
                    GuardPhase.CHECKING_WINDOW
                }
                else -> {
                    lastStatusText = "自由期 ${formatMin(continuousMs)}/${settings.freePeriodMinutes}分"
                    GuardPhase.FREE_PERIOD
                }
            }

            // 若切入瞬间即命中 30 分钟超限且距上次提醒超过 60 秒，立刻提醒（防止卡空隙反复重进无提示）
            if (phase == GuardPhase.ROLLING_TRIGGERED_CHECK) {
                val rollLeisure = rollingLeisureMs(nowMs)
                if (settings.strictRollingExit && rollLeisure >= rollingLimitMs) {
                    phase = GuardPhase.FORCE_EXIT_COUNTDOWN
                    return GuardAction.StartForceExit(
                        title = "半小时抖音额度已用完",
                        message = "近 ${settings.rollingWindowMinutes} 分钟内已刷非学习视频 ${formatMin(rollLeisure)}（上限 ${settings.rollingLimitMinutes} 分钟）。别卡 5 分钟空隙啦，倒计时结束自动回桌面。",
                        countdownSec = settings.forceExitCountdownSec,
                        rollingMinutes = rollTotal / 60_000.0
                    )
                }
                if (nowMs - rollingWarnNotifiedAtMs >= 60_000L) {
                    rollingWarnNotifiedAtMs = nowMs
                    lastRollingBreachActive = true
                    if (warningCount == 0) warningCount = 1
                    return GuardAction.ShowWarning(
                        title = "防卡空隙提醒 · 直接进入检测",
                        message = "近 ${settings.rollingWindowMinutes} 分钟内抖音已累计 ${formatMin(rollTotal)}（上限 ${settings.rollingLimitMinutes} 分钟）。已跳过自由期启动 ${settings.checkWindowMinutes} 分钟内容检测，若仍以刷娱乐视频为主将强制返回桌面。",
                        rollingMinutes = rollTotal / 60_000.0,
                        triggeredByRolling = true
                    )
                }
            }
            return GuardAction.None
        }

        // 已处于强制倒计时中，不重复触发
        if (phase == GuardPhase.FORCE_EXIT_COUNTDOWN) {
            return GuardAction.None
        }

        // 累加本次活跃时长到连续计时 & 30 分钟滑动窗口
        if (dt > 0L) {
            continuousMs += dt
            appendRollingSlice(nowMs - dt, nowMs, contentIsStudy)
        }

        val rollTotal = rollingTotalMs(nowMs)
        val rollLeisure = rollingLeisureMs(nowMs)

        // 核心规则 A：半小时连续检测（防卡 5 分钟空隙）
        if (settings.rollingEnabled && rollTotal >= rollingLimitMs) {
            // 严格直退模式：半小时非学习达到上限立即强退
            if (settings.strictRollingExit && rollLeisure >= rollingLimitMs) {
                phase = GuardPhase.FORCE_EXIT_COUNTDOWN
                lastStatusText = "半小时非学习已达上限，准备强退"
                return GuardAction.StartForceExit(
                    title = "半小时抖音额度已用完",
                    message = "近 ${settings.rollingWindowMinutes} 分钟内刷非学习视频已累计 ${formatMin(rollLeisure)}（上限 ${settings.rollingLimitMinutes} 分钟），即将返回桌面。",
                    countdownSec = settings.forceExitCountdownSec,
                    rollingMinutes = rollTotal / 60_000.0
                )
            }

            // 标准触发检测模式：立即打断自由期，进入 ROLLING_TRIGGERED_CHECK
            if (phase == GuardPhase.FREE_PERIOD || phase == GuardPhase.IDLE) {
                startCheckWindow(GuardPhase.ROLLING_TRIGGERED_CHECK)
                lastRollingBreachActive = true
                if (warningCount == 0) warningCount = 1
                rollingWarnNotifiedAtMs = nowMs
                lastStatusText = "半小时累计 ${formatMin(rollTotal)}，已触发检测"
                return GuardAction.ShowWarning(
                    title = "半小时抖音已达 ${settings.rollingLimitMinutes} 分钟",
                    message = "近 ${settings.rollingWindowMinutes} 分钟累计使用抖音 ${formatMin(rollTotal)}（防卡空隙生效），已跳过自由期立刻进入 ${settings.checkWindowMinutes} 分钟检测。若刷娱乐 > 学习一半将直接强退！",
                    rollingMinutes = rollTotal / 60_000.0,
                    triggeredByRolling = true
                )
            }
        }

        // 核心规则 B：v2.1 自由期满 20 分钟 → 进入 5 分钟检测窗口
        if (phase == GuardPhase.FREE_PERIOD) {
            if (continuousMs >= freeMs) {
                startCheckWindow(GuardPhase.CHECKING_WINDOW)
                lastStatusText = "自由期结束，进入 ${settings.checkWindowMinutes} 分钟内容检测"
            } else {
                lastStatusText = "自由期 ${formatMin(continuousMs)}/${settings.freePeriodMinutes}分 · 半小时 ${formatMin(rollTotal)}/${settings.rollingLimitMinutes}分"
            }
            return GuardAction.None
        }

        // 核心规则 C：5 分钟内容检测窗口（常规触发 或 半小时滑动窗口触发）
        if (phase == GuardPhase.CHECKING_WINDOW || phase == GuardPhase.ROLLING_TRIGGERED_CHECK) {
            if (dt > 0L) {
                checkWindowElapsedMs += dt
                if (contentIsStudy) {
                    checkStudySamples++
                } else {
                    checkLeisureSamples++
                }
            }

            val remainSec = ((checkMs - checkWindowElapsedMs).coerceAtLeast(0L) / 1000L)
            lastStatusText = "内容检测中（剩 ${remainSec}s）学习:$checkStudySamples 刷:$checkLeisureSamples"

            if (checkWindowElapsedMs >= checkMs) {
                val isOverLimit = isLeisureOverLimit(checkStudySamples, checkLeisureSamples)
                val studyCnt = checkStudySamples
                val leisureCnt = checkLeisureSamples
                // 重置本轮窗口计数准备下一轮
                checkWindowElapsedMs = 0L
                checkStudySamples = 0
                checkLeisureSamples = 0

                if (isOverLimit) {
                    warningCount++
                    // 第 1 次超标警告；连续第 2 次超标（或半小时已警告后仍刷娱乐）直接 10 秒强退
                    if (warningCount >= 2) {
                        phase = GuardPhase.FORCE_EXIT_COUNTDOWN
                        lastStatusText = "连续超标，进入 ${settings.forceExitCountdownSec} 秒强退"
                        return GuardAction.StartForceExit(
                            title = "该放下手机啦 · 时洄强制收网",
                            message = "过去 ${settings.checkWindowMinutes} 分钟检测未达标（学习 $studyCnt / 非学习 $leisureCnt），且近 ${settings.rollingWindowMinutes} 分钟抖音累计 ${formatMin(rollTotal)}。${settings.forceExitCountdownSec} 秒后自动返回桌面。",
                            countdownSec = settings.forceExitCountdownSec,
                            rollingMinutes = rollTotal / 60_000.0
                        )
                    } else {
                        lastStatusText = "第 1 次超标警告，继续 5 分钟复检"
                        return GuardAction.ShowWarning(
                            title = "别摸鱼啦 · 第一次警告",
                            message = "过去 ${settings.checkWindowMinutes} 分钟非学习视频偏多（学习 $studyCnt / 非学习 $leisureCnt，近 ${settings.rollingWindowMinutes} 分钟抖音累计 ${formatMin(rollTotal)}）。下一轮再超标将直接强制退回桌面！",
                            rollingMinutes = rollTotal / 60_000.0,
                            triggeredByRolling = (phase == GuardPhase.ROLLING_TRIGGERED_CHECK)
                        )
                    }
                } else {
                    // 认真学习达标：清空警告继续循环监测
                    val hadWarning = warningCount > 0
                    warningCount = 0
                    lastStatusText = "本轮判定认真学习（学习 $studyCnt / 非学习 $leisureCnt），继续守护"
                    if (hadWarning) {
                        return GuardAction.NotifyRecovered("本轮检测通过（学习 $studyCnt / 非学习 $leisureCnt），已清除警告，继续保持！")
                    }
                }
            }
        }

        return GuardAction.None
    }

    /**
     * v2.1 定稿判定口径：「刷视频 > 学习的一半」即超标。
     * 即 leisure * 2 > study（例如 study=0, leisure>=1 必超标；study=4, leisure=3 超标；study=4, leisure=2 达标）。
     */
    fun isLeisureOverLimit(studySamples: Int, leisureSamples: Int): Boolean {
        if (leisureSamples <= 0) return false
        return leisureSamples * 2 > studySamples
    }

    fun rollingTotalMs(nowMs: Long): Long {
        pruneRolling(nowMs)
        val windowStart = nowMs - settings.rollingWindowMinutes * 60_000L
        var total = 0L
        for (s in rollingSlices) {
            val a = maxOf(s.startMs, windowStart)
            val b = minOf(s.endMs, nowMs)
            if (b > a) total += (b - a)
        }
        return total
    }

    fun rollingLeisureMs(nowMs: Long): Long {
        pruneRolling(nowMs)
        val windowStart = nowMs - settings.rollingWindowMinutes * 60_000L
        var total = 0L
        for (s in rollingSlices) {
            if (s.isStudy) continue
            val a = maxOf(s.startMs, windowStart)
            val b = minOf(s.endMs, nowMs)
            if (b > a) total += (b - a)
        }
        return total
    }

    fun snapshot(nowMs: Long): GuardSnapshot {
        val rollTotal = rollingTotalMs(nowMs)
        val rollLeisure = rollingLeisureMs(nowMs)
        val rollLimitMs = settings.rollingLimitMinutes * 60_000L
        val mood = when {
            phase == GuardPhase.FORCE_EXIT_COUNTDOWN -> MascotMood.STRICT
            inMonitoredApp && settings.rollingEnabled && rollTotal >= rollLimitMs -> MascotMood.STRICT
            inMonitoredApp && warningCount >= 1 -> MascotMood.STRICT
            inMonitoredApp && (phase == GuardPhase.CHECKING_WINDOW || phase == GuardPhase.ROLLING_TRIGGERED_CHECK) -> MascotMood.WARN
            inMonitoredApp && settings.rollingEnabled && rollTotal >= (rollLimitMs * 2L / 3L) -> MascotMood.WARN
            else -> MascotMood.NORMAL
        }
        return GuardSnapshot(
            phase = phase,
            mood = mood,
            inMonitoredApp = inMonitoredApp,
            continuousMs = continuousMs,
            rollingTotalMs = rollTotal,
            rollingLeisureMs = rollLeisure,
            rollingWindowMs = settings.rollingWindowMinutes * 60_000L,
            rollingLimitMs = rollLimitMs,
            checkWindowElapsedMs = checkWindowElapsedMs,
            checkStudySamples = checkStudySamples,
            checkLeisureSamples = checkLeisureSamples,
            warningCount = warningCount,
            statusText = lastStatusText
        )
    }

    private fun startCheckWindow(targetPhase: GuardPhase) {
        phase = targetPhase
        checkWindowElapsedMs = 0L
        checkStudySamples = 0
        checkLeisureSamples = 0
    }

    private fun appendRollingSlice(startMs: Long, endMs: Long, isStudy: Boolean) {
        if (endMs <= startMs) return
        val last = rollingSlices.lastOrNull()
        // 合并相邻且分类相同的切片，控制队列极小（几十字节级内存）
        if (last != null && last.isStudy == isStudy && (startMs - last.endMs) <= 3_000L) {
            last.endMs = endMs
        } else {
            rollingSlices.addLast(RollingSlice(startMs, endMs, isStudy))
        }
    }

    private fun pruneRolling(nowMs: Long) {
        val cutoff = nowMs - settings.rollingWindowMinutes * 60_000L
        while (rollingSlices.isNotEmpty() && rollingSlices.first().endMs <= cutoff) {
            rollingSlices.removeFirst()
        }
    }

    private fun buildIdleStatus(nowMs: Long): String {
        val rollTotal = rollingTotalMs(nowMs)
        return if (rollTotal > 0L) {
            "近${settings.rollingWindowMinutes}分抖音 ${formatMin(rollTotal)}/${settings.rollingLimitMinutes}分"
        } else {
            "专注待命中"
        }
    }

    companion object {
        fun formatMin(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60L
            val s = totalSec % 60L
            return if (m > 0L) "${m}分${s}秒" else "${s}秒"
        }

        fun matchesStudyContent(texts: List<String>, keywords: List<String>): Boolean {
            if (texts.isEmpty() || keywords.isEmpty()) return false
            val joined = texts.joinToString(" ").lowercase()
            return keywords.any { kw ->
                val clean = kw.trim().lowercase()
                clean.isNotEmpty() && joined.contains(clean)
            }
        }
    }
}
