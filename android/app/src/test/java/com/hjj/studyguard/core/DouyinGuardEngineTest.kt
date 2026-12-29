package com.hjj.studyguard.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinGuardEngineTest {

    private fun advanceTicks(
        engine: DouyinGuardEngine,
        startMs: Long,
        seconds: Int,
        monitored: Boolean,
        screenOn: Boolean = true,
        isStudy: Boolean = false
    ): List<GuardAction> {
        val actions = ArrayList<GuardAction>()
        var t = startMs
        for (i in 0 until seconds) {
            t += 1000L
            val act = engine.onTick(t, monitored, screenOn, isStudy)
            if (act !is GuardAction.None) actions.add(act)
        }
        return actions
    }

    @Test
    fun antiFiveMinGap_rolling30mTriggersDetectionAt15Min() {
        val engine = DouyinGuardEngine(
            GuardSettings(
                freePeriodMinutes = 20,
                checkWindowMinutes = 5,
                resetLeaveMinutes = 5,
                rollingEnabled = true,
                rollingWindowMinutes = 30,
                rollingLimitMinutes = 15,
                strictRollingExit = false
            )
        )
        var t = 1_000_000_000L
        // 第 1 段：刷抖音 8 分钟（仍在 20 分钟自由期内）
        engine.onTick(t, true, true, false)
        val a1 = advanceTicks(engine, t, 8 * 60, monitored = true, isStudy = false)
        t += 8 * 60_000L
        assertTrue("8 分钟不应提前警告", a1.isEmpty())
        assertEquals(GuardPhase.FREE_PERIOD, engine.snapshot(t).phase)

        // 故意退出 6 分钟，卡 5 分钟空隙重置单次连续计时
        engine.onTick(t + 1000L, false, true, false)
        t += 6 * 60_000L
        engine.onTick(t, false, true, false)
        assertEquals("离开 6 分钟单次连续计时重置为 0", 0L, engine.snapshot(t).continuousMs)
        assertEquals("但 30 分钟滑动窗口仍完整保留 8 分钟", 8 * 60_000L, engine.rollingTotalMs(t))

        // 第 2 段：再次进入刷 7 分钟 → 单次仅 7 分钟(<20分)，但半小时累计满 15 分钟！
        engine.onTick(t + 1000L, true, true, false)
        t += 1000L
        val a2 = advanceTicks(engine, t, 7 * 60, monitored = true, isStudy = false)
        t += 7 * 60_000L

        assertTrue(
            "半小时内累计达 15 分钟必须打破自由期触发检测警告",
            a2.any { it is GuardAction.ShowWarning && it.triggeredByRolling }
        )
        val snap = engine.snapshot(t)
        assertEquals(GuardPhase.ROLLING_TRIGGERED_CHECK, snap.phase)
        assertEquals(MascotMood.STRICT, snap.mood)

        // 随后 5 分钟检测窗口内继续刷娱乐视频 → 直接升级 10 秒强退
        val a3 = advanceTicks(engine, t, 5 * 60, monitored = true, isStudy = false)
        t += 5 * 60_000L
        assertTrue("触发检测后继续刷娱乐应直接进入强退倒计时", a3.any { it is GuardAction.StartForceExit })
        assertEquals(GuardPhase.FORCE_EXIT_COUNTDOWN, engine.snapshot(t).phase)
    }

    @Test
    fun antiGap_reenterAfter5MinLeaveStillNoFreePeriodWhileRollingFull() {
        val engine = DouyinGuardEngine(GuardSettings())
        var t = 2_000_000_000L
        engine.onTick(t, true, true, false)
        advanceTicks(engine, t, 15 * 60, monitored = true, isStudy = false)
        t += 15 * 60_000L

        // 退出 6 分钟后再重进（此时距开始 21 分钟，30 分钟滑动窗口内仍有完整 15 分钟）
        engine.onTick(t + 1000L, false, true, false)
        t += 6 * 60_000L
        engine.onTick(t, false, true, false)

        val enterAct = engine.onTick(t + 1000L, true, true, false)
        assertEquals(GuardPhase.ROLLING_TRIGGERED_CHECK, engine.snapshot(t + 1000L).phase)
        assertTrue("重进瞬间半小时仍满 15 分，应立即警告并跳过自由期", enterAct is GuardAction.ShowWarning)
    }

    @Test
    fun rollingWindowSlidesOutAfter30Minutes() {
        val engine = DouyinGuardEngine(GuardSettings())
        var t = 3_000_000_000L
        engine.onTick(t, true, true, false)
        advanceTicks(engine, t, 10 * 60, monitored = true, isStudy = false)
        t += 10 * 60_000L

        // 离开 32 分钟后，早先的 10 分钟完全滑出 30 分钟窗口
        engine.onTick(t + 1000L, false, true, false)
        t += 32 * 60_000L
        engine.onTick(t, false, true, false)
        assertEquals(0L, engine.rollingTotalMs(t))

        engine.onTick(t + 1000L, true, true, false)
        assertEquals(GuardPhase.FREE_PERIOD, engine.snapshot(t + 1000L).phase)
    }

    @Test
    fun strictRollingExitImmediatelyStartsCountdownAt15Min() {
        val engine = DouyinGuardEngine(GuardSettings(strictRollingExit = true))
        var t = 4_000_000_000L
        engine.onTick(t, true, true, false)
        val acts = advanceTicks(engine, t, 15 * 60, monitored = true, isStudy = false)
        assertTrue("严格直退模式满 15 分非学习应直接强退", acts.any { it is GuardAction.StartForceExit })
    }

    @Test
    fun studyVideosPassDetectionAndClearWarning() {
        val engine = DouyinGuardEngine(GuardSettings())
        assertFalse("学习 200 / 非学习 100（刚好一半）不超标", engine.isLeisureOverLimit(200, 100))
        assertTrue("学习 200 / 非学习 101（超过一半）判超标", engine.isLeisureOverLimit(200, 101))
        assertTrue("纯刷视频必超标", engine.isLeisureOverLimit(0, 1))

        var t = 5_000_000_000L
        engine.onTick(t, true, true, false)
        // 先满 15 分非学习触发警告 + 进入 5 分钟检测窗口
        advanceTicks(engine, t, 15 * 60, monitored = true, isStudy = false)
        t += 15 * 60_000L
        assertEquals(1, engine.snapshot(t).warningCount)

        // 检测窗口内认真看学习视频 5 分钟 → 达标并清空警告
        val acts = advanceTicks(engine, t, 5 * 60, monitored = true, isStudy = true)
        t += 5 * 60_000L
        assertTrue("认真学习应收到达标恢复通知", acts.any { it is GuardAction.NotifyRecovered })
        assertEquals(0, engine.snapshot(t).warningCount)
    }

    @Test
    fun rollingSlicesPersistAndRestoreAccurately() {
        val engine1 = DouyinGuardEngine(GuardSettings())
        var t = 6_000_000_000L
        engine1.onTick(t, true, true, false)
        advanceTicks(engine1, t, 9 * 60, monitored = true, isStudy = false)
        t += 9 * 60_000L

        val raw = engine1.serializeRollingSlices(t)
        val engine2 = DouyinGuardEngine(GuardSettings())
        engine2.restoreRollingSlices(raw, t)
        assertEquals(9 * 60_000L, engine2.rollingTotalMs(t))
        assertEquals(9 * 60_000L, engine2.rollingLeisureMs(t))
    }

    @Test
    fun bottomTextStudyKeywordMatchingWorks() {
        val kws = GuardSettings.DEFAULT_STUDY_KEYWORDS
        assertTrue(DouyinGuardEngine.matchesStudyContent(listOf("2026六级高频词汇精讲 #英语学习"), kws))
        assertTrue(DouyinGuardEngine.matchesStudyContent(listOf("达芬奇调色教程 电影感拉满"), kws))
        assertFalse(DouyinGuardEngine.matchesStudyContent(listOf("搞笑猫猫合集 笑死我了"), kws))
    }
}
