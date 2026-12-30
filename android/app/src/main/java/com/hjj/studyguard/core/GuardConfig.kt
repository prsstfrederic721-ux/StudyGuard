package com.hjj.studyguard.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 轻量本地配置存储（SharedPreferences，零外部依赖）。
 */
data class GuardSettings(
    val freePeriodMinutes: Int = 20,
    val checkWindowMinutes: Int = 5,
    val resetLeaveMinutes: Int = 5,
    val rollingEnabled: Boolean = true,
    val rollingWindowMinutes: Int = 30,
    val rollingLimitMinutes: Int = 15,
    val strictRollingExit: Boolean = false,
    val forceExitCountdownSec: Int = 10,
    val floatingEnabled: Boolean = true,
    val floatingSizeDp: Int = 64,
    val floatingIdleAlpha: Float = 0.72f,
    val floatingPosX: Int = -1,
    val floatingPosY: Int = -1,
    val monitoredPackages: Set<String> = DEFAULT_MONITORED_PACKAGES,
    val studyKeywords: List<String> = DEFAULT_STUDY_KEYWORDS,
    val ntfyEnabled: Boolean = false,
    val ntfyTopic: String = "",
    val sleepTargetHour: Int = 1,
    val sleepTargetMin: Int = 30
) {
    companion object {
        const val DEFAULT_NTFY_TOPIC = "YOUR_NTFY_TOPIC"

        // Topic names are a single URL path segment; reject the legacy example too.
        private val NTFY_TOPIC_PATTERN = Regex("[A-Za-z0-9_-]{1,64}")

        fun isValidNtfyTopic(topic: String): Boolean {
            val value = topic.trim()
            return NTFY_TOPIC_PATTERN.matches(value) && !value.equals(DEFAULT_NTFY_TOPIC, ignoreCase = true)
        }

        fun canReportNtfy(enabled: Boolean, topic: String): Boolean = enabled && isValidNtfyTopic(topic)

        val DEFAULT_MONITORED_PACKAGES: Set<String> = linkedSetOf(
            "com.ss.android.ugc.aweme",       // 抖音
            "com.ss.android.ugc.aweme.lite",  // 抖音极速版
            "com.ss.android.ugc.live"         // 抖音火山版
        )

        val CANDIDATE_VIDEO_APPS: List<Pair<String, String>> = listOf(
            "com.ss.android.ugc.aweme" to "抖音",
            "com.ss.android.ugc.aweme.lite" to "抖音极速版",
            "com.ss.android.ugc.live" to "抖音火山版",
            "com.smile.gifmaker" to "快手",
            "com.kuaishou.nebula" to "快手极速版",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.xingin.xhs" to "小红书",
            "com.sina.weibo" to "微博"
        )

        val DEFAULT_STUDY_KEYWORDS: List<String> = listOf(
            "英语", "六级", "四级", "雅思", "托福", "cet6", "cet4", "ielts",
            "单词", "词汇", "听力", "阅读", "真题", "作文", "语法", "口语", "精读", "背诵",
            "考研", "保研", "留学", "面试", "简历", "论文", "学术", "知网", "文献",
            "编导", "导演", "分镜", "视听", "摄影", "布光", "运镜", "剪辑", "调色", "达芬奇",
            "premiere", "after effects", "blender", "3d打印", "建模", "渲染", "教程",
            "干货", "科普", "笔记", "学习", "自习", "复盘", "课程", "高数", "线代",
            "编程", "代码", "python", "kotlin", "android", "算法", "纪录片", "刷题"
        )
    }
}

class GuardConfigStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(): GuardSettings {
        val pkgsRaw = prefs.getString(KEY_MONITORED_PKGS, null)
        val pkgs = if (pkgsRaw.isNullOrBlank()) {
            GuardSettings.DEFAULT_MONITORED_PACKAGES
        } else {
            pkgsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }

        val kwRaw = prefs.getString(KEY_STUDY_KEYWORDS, null)
        val kws = if (kwRaw.isNullOrBlank()) {
            GuardSettings.DEFAULT_STUDY_KEYWORDS
        } else {
            kwRaw.split("|", ",", "，", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        }

        val ntfyTopic = prefs.getString(KEY_NTFY_TOPIC, "")?.trim().orEmpty()
            .takeIf { GuardSettings.isValidNtfyTopic(it) }.orEmpty()

        return GuardSettings(
            freePeriodMinutes = prefs.getInt(KEY_FREE_MIN, 20).coerceIn(1, 120),
            checkWindowMinutes = prefs.getInt(KEY_CHECK_MIN, 5).coerceIn(1, 30),
            resetLeaveMinutes = prefs.getInt(KEY_RESET_LEAVE_MIN, 5).coerceIn(1, 60),
            rollingEnabled = prefs.getBoolean(KEY_ROLLING_ENABLED, true),
            rollingWindowMinutes = prefs.getInt(KEY_ROLLING_WINDOW_MIN, 30).coerceIn(10, 180),
            rollingLimitMinutes = prefs.getInt(KEY_ROLLING_LIMIT_MIN, 15).coerceIn(1, 120),
            strictRollingExit = prefs.getBoolean(KEY_STRICT_ROLLING_EXIT, false),
            forceExitCountdownSec = prefs.getInt(KEY_COUNTDOWN_SEC, 10).coerceIn(3, 30),
            floatingEnabled = prefs.getBoolean(KEY_FLOATING_ENABLED, true),
            floatingSizeDp = prefs.getInt(KEY_FLOATING_SIZE_DP, 64).coerceIn(44, 96),
            floatingIdleAlpha = prefs.getFloat(KEY_FLOATING_ALPHA, 0.72f).coerceIn(0.25f, 1.0f),
            floatingPosX = prefs.getInt(KEY_FLOATING_X, -1),
            floatingPosY = prefs.getInt(KEY_FLOATING_Y, -1),
            monitoredPackages = pkgs,
            studyKeywords = kws,
            ntfyEnabled = GuardSettings.canReportNtfy(prefs.getBoolean(KEY_NTFY_ENABLED, false), ntfyTopic),
            ntfyTopic = ntfyTopic,
            sleepTargetHour = prefs.getInt(KEY_SLEEP_HOUR, 1).coerceIn(0, 5),
            sleepTargetMin = prefs.getInt(KEY_SLEEP_MIN, 30).coerceIn(0, 59)
        )
    }

    fun save(settings: GuardSettings) {
        prefs.edit()
            .putInt(KEY_FREE_MIN, settings.freePeriodMinutes)
            .putInt(KEY_CHECK_MIN, settings.checkWindowMinutes)
            .putInt(KEY_RESET_LEAVE_MIN, settings.resetLeaveMinutes)
            .putBoolean(KEY_ROLLING_ENABLED, settings.rollingEnabled)
            .putInt(KEY_ROLLING_WINDOW_MIN, settings.rollingWindowMinutes)
            .putInt(KEY_ROLLING_LIMIT_MIN, settings.rollingLimitMinutes)
            .putBoolean(KEY_STRICT_ROLLING_EXIT, settings.strictRollingExit)
            .putInt(KEY_COUNTDOWN_SEC, settings.forceExitCountdownSec)
            .putBoolean(KEY_FLOATING_ENABLED, settings.floatingEnabled)
            .putInt(KEY_FLOATING_SIZE_DP, settings.floatingSizeDp)
            .putFloat(KEY_FLOATING_ALPHA, settings.floatingIdleAlpha)
            .putInt(KEY_FLOATING_X, settings.floatingPosX)
            .putInt(KEY_FLOATING_Y, settings.floatingPosY)
            .putString(KEY_MONITORED_PKGS, settings.monitoredPackages.joinToString(","))
            .putString(KEY_STUDY_KEYWORDS, settings.studyKeywords.joinToString("|"))
            .putBoolean(KEY_NTFY_ENABLED, GuardSettings.canReportNtfy(settings.ntfyEnabled, settings.ntfyTopic))
            .putString(KEY_NTFY_TOPIC, settings.ntfyTopic.trim().takeIf { GuardSettings.isValidNtfyTopic(it) }.orEmpty())
            .putInt(KEY_SLEEP_HOUR, settings.sleepTargetHour)
            .putInt(KEY_SLEEP_MIN, settings.sleepTargetMin)
            .apply()
    }

    fun saveFloatingPosition(x: Int, y: Int) {
        prefs.edit()
            .putInt(KEY_FLOATING_X, x)
            .putInt(KEY_FLOATING_Y, y)
            .apply()
    }

    fun loadRollingSlicesRaw(): String = prefs.getString(KEY_ROLLING_SLICES, "") ?: ""

    fun saveRollingSlicesRaw(raw: String) {
        prefs.edit().putString(KEY_ROLLING_SLICES, raw).apply()
    }

    fun loadCustomCategories(): Map<String, AppCategory> {
        val raw = prefs.getString(KEY_CUSTOM_CATEGORIES, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, AppCategory>()
        for (item in raw.split(";")) {
            val parts = item.split("=")
            if (parts.size == 2) {
                val cat = runCatching { AppCategory.valueOf(parts[1]) }.getOrNull()
                if (cat != null && parts[0].isNotBlank()) {
                    out[parts[0]] = cat
                }
            }
        }
        return out
    }

    fun setCustomCategory(pkg: String, category: AppCategory) {
        val map = loadCustomCategories().toMutableMap()
        map[pkg] = category
        val serialized = map.entries.joinToString(";") { "${it.key}=${it.value.name}" }
        prefs.edit().putString(KEY_CUSTOM_CATEGORIES, serialized).apply()
    }

    companion object {
        private const val PREF_NAME = "study_guard_v3_prefs"
        private const val KEY_FREE_MIN = "free_min"
        private const val KEY_CHECK_MIN = "check_min"
        private const val KEY_RESET_LEAVE_MIN = "reset_leave_min"
        private const val KEY_ROLLING_ENABLED = "rolling_enabled"
        private const val KEY_ROLLING_WINDOW_MIN = "rolling_window_min"
        private const val KEY_ROLLING_LIMIT_MIN = "rolling_limit_min"
        private const val KEY_STRICT_ROLLING_EXIT = "strict_rolling_exit"
        private const val KEY_COUNTDOWN_SEC = "countdown_sec"
        private const val KEY_FLOATING_ENABLED = "floating_enabled"
        private const val KEY_FLOATING_SIZE_DP = "floating_size_dp"
        private const val KEY_FLOATING_ALPHA = "floating_alpha"
        private const val KEY_FLOATING_X = "floating_x"
        private const val KEY_FLOATING_Y = "floating_y"
        private const val KEY_MONITORED_PKGS = "monitored_pkgs"
        private const val KEY_STUDY_KEYWORDS = "study_keywords"
        private const val KEY_NTFY_ENABLED = "ntfy_enabled"
        private const val KEY_NTFY_TOPIC = "ntfy_topic"
        private const val KEY_SLEEP_HOUR = "sleep_hour"
        private const val KEY_SLEEP_MIN = "sleep_min"
        private const val KEY_ROLLING_SLICES = "rolling_slices_v3"
        private const val KEY_CUSTOM_CATEGORIES = "custom_categories_v3"
    }
}
