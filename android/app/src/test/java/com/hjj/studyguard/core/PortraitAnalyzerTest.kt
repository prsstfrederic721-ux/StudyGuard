package com.hjj.studyguard.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PortraitAnalyzerTest {

    @Test
    fun hourlySlicingAndLateNightPortraitAreExact() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 30, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = cal.timeInMillis
        val dayEnd = dayStart + 86_400_000L

        // 01:20 ~ 02:10 刷抖音 50 分钟（其中 01:30 后熬夜 40 分钟；小时1=40分、小时2=10分）
        val s1Start = dayStart + (1 * 60 + 20) * 60_000L
        val s1End = dayStart + (2 * 60 + 10) * 60_000L

        // 10:00 ~ 10:45 背单词 45 分钟
        val s2Start = dayStart + 10 * 3_600_000L
        val s2End = s2Start + 45 * 60_000L

        val screens = listOf(
            ScreenSessionRecord(s1Start, s1End, unlocks = 2),
            ScreenSessionRecord(s2Start, s2End, unlocks = 1)
        )
        val apps = listOf(
            TimeRangeSession(s1Start, s1End, "com.ss.android.ugc.aweme", "抖音", AppCategory.ENTERTAINMENT),
            TimeRangeSession(s2Start, s2End, "cn.ciye.words", "词页", AppCategory.STUDY)
        )

        val portrait = PortraitAnalyzer.analyzeDay(
            dayStartMs = dayStart,
            dayEndMs = dayEnd,
            screenSessions = screens,
            appSessions = apps,
            sleepTargetHour = 1,
            sleepTargetMin = 30
        )

        assertEquals(95 * 60_000L, portrait.totalScreenOnMs)
        assertEquals(3, portrait.unlockCount)
        assertEquals(50 * 60_000L, portrait.longestSessionMs)
        assertEquals(40 * 60_000L, portrait.hourlyCategoryMs[1][AppCategory.ENTERTAINMENT.ordinal])
        assertEquals(10 * 60_000L, portrait.hourlyCategoryMs[2][AppCategory.ENTERTAINMENT.ordinal])
        assertEquals(45 * 60_000L, portrait.hourlyCategoryMs[10][AppCategory.STUDY.ordinal])
        assertEquals("01:30 后熬夜应为 40 分钟", 40 * 60_000L, portrait.lateNightMs)
        assertEquals(50 * 60_000L, portrait.douyinTotalMs)
        assertEquals(1, portrait.peakEntertainmentHour)
        assertTrue(portrait.portraitTags.contains("深夜熬夜玩机"))
        assertTrue(portrait.portraitTags.contains("抖音重度刷屏"))
        assertEquals("com.ss.android.ugc.aweme", portrait.topApps.first().pkg)
    }
}
