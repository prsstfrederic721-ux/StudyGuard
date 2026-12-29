package com.hjj.studyguard.core

import java.util.Calendar

enum class AppCategory(val label: String, val colorInt: Int) {
    STUDY("学习效率", 0xFF34D399.toInt()),
    ENTERTAINMENT("短视频娱乐", 0xFFEF4444.toInt()),
    SOCIAL("社交通讯", 0xFF60A5FA.toInt()),
    GAME("游戏", 0xFFF59E0B.toInt()),
    OTHER("工具其他", 0xFF94A3B8.toInt())
}

data class TimeRangeSession(
    val startMs: Long,
    val endMs: Long,
    val pkg: String = "",
    val label: String = "",
    val category: AppCategory = AppCategory.OTHER
)

data class ScreenSessionRecord(
    val startMs: Long,
    val endMs: Long,
    val unlocks: Int
)

data class AppUsageRow(
    val pkg: String,
    val label: String,
    val category: AppCategory,
    val durationMs: Long,
    val launchCount: Int
)

data class DayPortrait(
    val dayStartMs: Long,
    val totalScreenOnMs: Long,
    val unlockCount: Int,
    val avgSessionMs: Long,
    val longestSessionMs: Long,
    val hourlyCategoryMs: Array<LongArray>, // [24][5]
    val categoryTotalsMs: Map<AppCategory, Long>,
    val peakHour: Int,
    val peakEntertainmentHour: Int,
    val lateNightMs: Long,
    val douyinTotalMs: Long,
    val topApps: List<AppUsageRow>,
    val portraitTags: List<String>,
    val summaryText: String
)

object AppClassifier {
    private val entertainmentPkgs = setOf(
        "com.ss.android.ugc.aweme",
        "com.ss.android.ugc.aweme.lite",
        "com.ss.android.ugc.live",
        "com.smile.gifmaker",
        "com.kuaishou.nebula",
        "tv.danmaku.bili",
        "com.xingin.xhs",
        "com.sina.weibo",
        "com.zhihu.android",
        "com.qiyi.video",
        "com.tencent.qqlive",
        "com.youku.phone",
        "com.google.android.youtube",
        "com.netease.cloudmusic",
        "com.luna.music", // 汽水音乐
        "com.tencent.qqmusic",
        "com.dragon.read"
    )

    private val studyPkgs = setOf(
        "com.maimemo.android.momo",
        "cn.com.langeasy.LangEasyLexis",
        "com.jiongji.andriod.card",
        "com.shanbay.sentence",
        "com.shanbay.words",
        "com.ichi2.anki",
        "cn.ciye.words",
        "com.earflow.app",
        "com.chaoxing.mobile",
        "cn.wps.moffice_eng",
        "notion.id",
        "md.obsidian",
        "com.larus.nova",        // 豆包
        "com.openai.chatgpt",
        "com.deepseek.chat",
        "com.moonshot.kimichat",
        "com.microsoft.office.word",
        "com.microsoft.office.excel",
        "com.microsoft.office.powerpoint",
        "com.shizhang.ledger",
        "com.youdao.dict",
        "com.eusoft.eudic",
        "com.fltrp.u"
    )

    private val socialPkgs = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "org.telegram.messenger",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "com.tencent.wework",
        "com.tencent.wemeet.app",
        "com.instagram.android",
        "com.twitter.android"
    )

    private val gameKeywords = listOf(
        "genshin", "yuanshen", "mihoyo", "hoyoverse", "tmgp", "unity3d",
        "game", "pubg", "sgame", "honkai", "starrail", "zzz", "kurogame",
        "hypergryph", "arknights", "minecraft", "roblox"
    )

    fun classify(pkg: String, label: String = "", customMap: Map<String, AppCategory> = emptyMap()): AppCategory {
        customMap[pkg]?.let { return it }
        if (pkg in entertainmentPkgs) return AppCategory.ENTERTAINMENT
        if (pkg in studyPkgs) return AppCategory.STUDY
        if (pkg in socialPkgs) return AppCategory.SOCIAL

        val lowerPkg = pkg.lowercase()
        val lowerLbl = label.lowercase()
        if (gameKeywords.any { lowerPkg.contains(it) } ||
            lowerLbl.contains("原神") || lowerLbl.contains("崩坏") || lowerLbl.contains("王者") ||
            lowerLbl.contains("游戏") || lowerLbl.contains("鸣潮")
        ) {
            return AppCategory.GAME
        }
        if (lowerLbl.contains("抖音") || lowerLbl.contains("快手") || lowerLbl.contains("哔哩") ||
            lowerLbl.contains("小红书") || lowerLbl.contains("微博") || lowerLbl.contains("视频")
        ) {
            return AppCategory.ENTERTAINMENT
        }
        if (lowerLbl.contains("单词") || lowerLbl.contains("英语") || lowerLbl.contains("词典") ||
            lowerLbl.contains("学习") || lowerLbl.contains("笔记") || lowerLbl.contains("文档") ||
            lowerLbl.contains("豆包") || lowerLbl.contains("wps")
        ) {
            return AppCategory.STUDY
        }
        if (lowerLbl.contains("微信") || lowerLbl.contains("qq") || lowerLbl.contains("飞书") ||
            lowerLbl.contains("钉钉") || lowerLbl.contains("邮件")
        ) {
            return AppCategory.SOCIAL
        }
        return AppCategory.OTHER
    }

    fun isSystemNoisePackage(pkg: String): Boolean {
        if (pkg.isBlank()) return true
        return pkg == "com.android.systemui" ||
            pkg == "android" ||
            pkg.contains("inputmethod") ||
            pkg.contains("keyboard") ||
            pkg.contains("ime.") ||
            pkg == "com.samsung.android.honeyboard" ||
            pkg == "com.sohu.inputmethod.sogou" ||
            pkg == "com.baidu.input"
    }
}

object PortraitAnalyzer {
    fun analyzeDay(
        dayStartMs: Long,
        dayEndMs: Long,
        screenSessions: List<ScreenSessionRecord>,
        appSessions: List<TimeRangeSession>,
        sleepTargetHour: Int = 1,
        sleepTargetMin: Int = 30
    ): DayPortrait {
        var totalScreenOnMs = 0L
        var unlockCount = 0
        var longestSessionMs = 0L
        var validScreenSessions = 0

        for (s in screenSessions) {
            val a = maxOf(s.startMs, dayStartMs)
            val b = minOf(s.endMs, dayEndMs)
            if (b > a) {
                val d = b - a
                totalScreenOnMs += d
                if (d > longestSessionMs) longestSessionMs = d
                validScreenSessions++
            }
            if (s.startMs in dayStartMs until dayEndMs) {
                unlockCount += s.unlocks.coerceAtLeast(1)
            }
        }

        val hourly = Array(24) { LongArray(AppCategory.entries.size) }
        val categoryTotals = LinkedHashMap<AppCategory, Long>()
        for (c in AppCategory.entries) categoryTotals[c] = 0L

        val appDurations = LinkedHashMap<String, Long>()
        val appLaunches = LinkedHashMap<String, Int>()
        val appLabels = LinkedHashMap<String, String>()
        val appCats = LinkedHashMap<String, AppCategory>()
        var douyinTotalMs = 0L
        var lateNightMs = 0L
        val lateNightStartMs = dayStartMs + (sleepTargetHour * 60L + sleepTargetMin) * 60_000L
        val lateNightEndMs = dayStartMs + 6L * 3_600_000L

        val cal = Calendar.getInstance()
        for (s in appSessions) {
            val a = maxOf(s.startMs, dayStartMs)
            val b = minOf(s.endMs, dayEndMs)
            if (b <= a) continue
            val dur = b - a
            val catIdx = s.category.ordinal
            categoryTotals[s.category] = (categoryTotals[s.category] ?: 0L) + dur

            appDurations[s.pkg] = (appDurations[s.pkg] ?: 0L) + dur
            appLaunches[s.pkg] = (appLaunches[s.pkg] ?: 0) + 1
            if (s.label.isNotBlank()) appLabels[s.pkg] = s.label
            appCats[s.pkg] = s.category

            if (s.pkg.startsWith("com.ss.android.ugc.aweme") || s.pkg == "com.ss.android.ugc.live") {
                douyinTotalMs += dur
            }

            // 精确区间交集计算深夜熬夜玩机时长（例如 01:30–06:00）
            val lnA = maxOf(a, lateNightStartMs)
            val lnB = minOf(b, lateNightEndMs)
            if (lnB > lnA) {
                lateNightMs += (lnB - lnA)
            }

            // 按小时精准切片，构造 24 小时时间画像
            var cursor = a
            while (cursor < b) {
                cal.timeInMillis = cursor
                val hour = cal.get(Calendar.HOUR_OF_DAY)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val nextHourMs = cal.timeInMillis + 3_600_000L
                val segEnd = minOf(b, nextHourMs)
                val segDur = segEnd - cursor
                hourly[hour][catIdx] += segDur
                cursor = segEnd
            }
        }

        // 若未捕获到开屏记录，用应用前台总和兜底
        val appSumMs = categoryTotals.values.sum()
        if (totalScreenOnMs < appSumMs) {
            totalScreenOnMs = appSumMs
        }

        val avgSessionMs = if (validScreenSessions > 0) totalScreenOnMs / validScreenSessions else 0L

        var peakHour = -1
        var peakHourMs = 0L
        var peakEntHour = -1
        var peakEntMs = 0L
        for (h in 0..23) {
            val sumH = hourly[h].sum()
            if (sumH > peakHourMs) {
                peakHourMs = sumH
                peakHour = h
            }
            val entH = hourly[h][AppCategory.ENTERTAINMENT.ordinal] + hourly[h][AppCategory.GAME.ordinal]
            if (entH > peakEntMs) {
                peakEntMs = entH
                peakEntHour = h
            }
        }

        val topApps = appDurations.entries
            .sortedByDescending { it.value }
            .map { (pkg, dur) ->
                AppUsageRow(
                    pkg = pkg,
                    label = appLabels[pkg] ?: pkg,
                    category = appCats[pkg] ?: AppCategory.OTHER,
                    durationMs = dur,
                    launchCount = appLaunches[pkg] ?: 1
                )
            }

        val entMs = (categoryTotals[AppCategory.ENTERTAINMENT] ?: 0L) + (categoryTotals[AppCategory.GAME] ?: 0L)
        val studyMs = categoryTotals[AppCategory.STUDY] ?: 0L
        val denom = maxOf(appSumMs, 1L)
        val entRatio = entMs.toDouble() / denom
        val studyRatio = studyMs.toDouble() / denom

        val tags = ArrayList<String>()
        if (lateNightMs >= 15 * 60_000L) tags.add("深夜熬夜玩机")
        if (douyinTotalMs >= 45 * 60_000L) tags.add("抖音重度刷屏")
        else if (douyinTotalMs >= 20 * 60_000L) tags.add("短视频偏高")
        if (unlockCount >= 50) tags.add("高频碎片解锁")
        if (longestSessionMs >= 45 * 60_000L) tags.add("单次连刷过长")
        if (studyRatio >= 0.45 && appSumMs >= 10 * 60_000L) tags.add("学习专注型")
        if (tags.isEmpty()) {
            tags.add(if (totalScreenOnMs < 30 * 60_000L) "轻度自律用机" else "日常平稳用机")
        }

        val summary = buildString {
            append("开屏 ").append(formatDurationShort(totalScreenOnMs))
            if (unlockCount > 0) append("（解锁 ${unlockCount} 次）")
            if (peakEntHour >= 0 && peakEntMs >= 5 * 60_000L) {
                append("，娱乐高发在 %02d:00–%02d:00".format(peakEntHour, (peakEntHour + 1) % 24))
            } else if (peakHour >= 0 && peakHourMs >= 5 * 60_000L) {
                append("，用机高峰在 %02d:00–%02d:00".format(peakHour, (peakHour + 1) % 24))
            }
            if (lateNightMs >= 5 * 60_000L) {
                append("，%02d:%02d后熬夜用机 %s".format(sleepTargetHour, sleepTargetMin, formatDurationShort(lateNightMs)))
            }
            if (entRatio >= 0.5 && entMs >= 15 * 60_000L) {
                append("；娱乐占比 %.0f%%，建议收手。".format(entRatio * 100))
            } else if (studyRatio >= 0.4 && studyMs >= 10 * 60_000L) {
                append("；学习效率占比 %.0f%%，状态不错。".format(studyRatio * 100))
            } else {
                append("。")
            }
        }

        return DayPortrait(
            dayStartMs = dayStartMs,
            totalScreenOnMs = totalScreenOnMs,
            unlockCount = unlockCount,
            avgSessionMs = avgSessionMs,
            longestSessionMs = longestSessionMs,
            hourlyCategoryMs = hourly,
            categoryTotalsMs = categoryTotals,
            peakHour = peakHour,
            peakEntertainmentHour = peakEntHour,
            lateNightMs = lateNightMs,
            douyinTotalMs = douyinTotalMs,
            topApps = topApps,
            portraitTags = tags,
            summaryText = summary
        )
    }

    fun dayBounds(daysAgo: Int = 0, nowMs: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        cal.add(Calendar.DAY_OF_YEAR, -daysAgo)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        val end = if (daysAgo == 0) nowMs else start + 86_400_000L
        return start to end
    }

    fun formatDurationShort(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(0L)
        val h = totalMin / 60L
        val m = totalMin % 60L
        return when {
            h > 0L -> "${h}小时${m}分"
            totalMin > 0L -> "${m}分钟"
            else -> "${(ms / 1000L).coerceAtLeast(0L)}秒"
        }
    }
}
