package com.hjj.studyguard.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.hjj.studyguard.BuildConfig
import com.hjj.studyguard.R
import com.hjj.studyguard.core.AppCategory
import com.hjj.studyguard.core.AppUsageRow
import com.hjj.studyguard.core.GuardSettings
import com.hjj.studyguard.core.MascotMood
import com.hjj.studyguard.core.NtfyReporter
import com.hjj.studyguard.core.PortraitAnalyzer
import com.hjj.studyguard.data.PermissionHelper
import com.hjj.studyguard.service.GuardForegroundService
import com.hjj.studyguard.service.GuardRuntime
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简高性能主控制台（纯原生 Android View，冷启动 < 150ms，退出即释放视图树，不拖慢前台软件）。
 */
class MainActivity : Activity() {

    private lateinit var runtime: GuardRuntime
    private lateinit var contentContainer: FrameLayout
    private val navTabs = ArrayList<TextView>()

    private var currentTab = 0          // 0=时间画像, 1=应用时长, 2=规则与设置
    private var selectedDayOffset = 0   // 0=今日, 1=昨日
    private var selectedAppFilter: AppCategory? = null
    private var appUsageRangeDays = 1   // 1=今日, 2=昨日, 7=近7天

    private val bgMain = 0xFF0F1320.toInt()
    private val bgCard = 0xFF181F34.toInt()
    private val bgCardAlt = 0xFF1F2842.toInt()
    private val strokeCard = 0xFF2B3654.toInt()
    private val accentCrimson = 0xFFC8202A.toInt()
    private val textPrimary = 0xFFF1F5F9.toInt()
    private val textSecondary = 0xFF94A3B8.toInt()
    private val colorGreen = 0xFF34D399.toInt()
    private val colorAmber = 0xFFF59E0B.toInt()
    private val colorRed = 0xFFEF4444.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = GuardRuntime.get(this)
        GuardForegroundService.ensureRunning(this)
        requestNotificationPermissionIfNeeded()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgMain)
        }

        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(contentContainer)
        root.addView(buildBottomNav())
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        GuardForegroundService.ensureRunning(this)
        runtime.floatingManager.refreshMascotVisibility()
        renderCurrentTab()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionHelper.hasNotificationPermission(this)
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun buildBottomNav(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF13192B.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(12))
        }
        val labels = listOf("时间画像", "应用时长", "规则与设置")
        navTabs.clear()
        labels.forEachIndexed { idx, label ->
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(dp(6), dp(9), dp(6), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    if (currentTab != idx) {
                        currentTab = idx
                        renderCurrentTab()
                    }
                }
            }
            navTabs.add(tv)
            bar.addView(tv)
        }
        updateNavStyles()
        return bar
    }

    private fun updateNavStyles() {
        navTabs.forEachIndexed { idx, tv ->
            val active = idx == currentTab
            tv.setTextColor(if (active) Color.WHITE else textSecondary)
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (active) accentCrimson else Color.TRANSPARENT)
            }
        }
    }

    private fun renderCurrentTab() {
        updateNavStyles()
        contentContainer.removeAllViews()
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(22))
        }

        when (currentTab) {
            0 -> buildPortraitTab(body)
            1 -> buildAppsUsageTab(body)
            2 -> buildSettingsTab(body)
        }

        scroll.addView(body)
        contentContainer.addView(scroll)
    }

    // ─────────────────────────── TAB 0: 玩手机时间画像 ───────────────────────────

    private fun buildPortraitTab(parent: LinearLayout) {
        val cfg = runtime.settings
        val customCats = runtime.configStore.loadCustomCategories()
        val snap = runtime.currentSnapshot()

        val portrait = runtime.usageMerger.buildDayPortrait(
            daysAgo = selectedDayOffset,
            customCategories = customCats,
            sleepTargetHour = cfg.sleepTargetHour,
            sleepTargetMin = cfg.sleepTargetMin,
            liveScreenStartMs = runtime.liveScreenStartMs,
            liveAppPkg = runtime.currentForegroundPkg,
            liveAppStartMs = runtime.currentAppStartMs
        )
        val sevenDays = runtime.usageMerger.buildMultiDaySummary(
            days = 7,
            customCategories = customCats,
            sleepTargetHour = cfg.sleepTargetHour,
            sleepTargetMin = cfg.sleepTargetMin,
            liveScreenStartMs = runtime.liveScreenStartMs,
            liveAppPkg = runtime.currentForegroundPkg,
            liveAppStartMs = runtime.currentAppStartMs
        )

        // 顶部时洄状态头卡
        val header = makeCard(LinearLayout.HORIZONTAL).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val avatarRes = when (snap.mood) {
            MascotMood.NORMAL -> R.drawable.chibi_normal
            MascotMood.WARN -> R.drawable.chibi_warn
            MascotMood.STRICT -> R.drawable.chibi_strict
        }
        header.addView(ImageView(this).apply {
            setImageResource(avatarRes)
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply { marginEnd = dp(12) }
        })

        val headTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headTextCol.addView(label("学习监督 · 时洄守护 v${BuildConfig.VERSION_NAME}", 16f, textPrimary, bold = true))
        val a11yOn = PermissionHelper.isAccessibilityEnabled(this)
        val statusColor = if (a11yOn) colorGreen else colorAmber
        val statusLine = if (a11yOn) "● 后台运行中 · ${snap.statusText}" else "● 请先开启无障碍服务以启动实时监管"
        headTextCol.addView(label(statusLine, 12f, statusColor).apply { setPadding(0, dp(3), 0, 0) })

        val daySwitchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        daySwitchRow.addView(pillButton("今日", selectedDayOffset == 0) {
            selectedDayOffset = 0
            renderCurrentTab()
        })
        daySwitchRow.addView(pillButton("昨日", selectedDayOffset == 1) {
            selectedDayOffset = 1
            renderCurrentTab()
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(6) } })
        daySwitchRow.addView(pillButton("刷新", false) {
            renderCurrentTab()
            Toast.makeText(this, "统计已刷新", Toast.LENGTH_SHORT).show()
        })
        headTextCol.addView(daySwitchRow)
        header.addView(headTextCol)
        parent.addView(header)

        // 权限自检健康条
        buildPermissionBanner(parent)

        // 4 格核心指标卡（2×2）
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lpMatchWrap(topDp = 10)
        }
        val dayLabel = if (selectedDayOffset == 0) "今日" else "昨日"
        row1.addView(
            metricTile(
                title = "${dayLabel}手机开屏时长",
                bigValue = PortraitAnalyzer.formatDurationShort(portrait.totalScreenOnMs),
                sub = "解锁 ${portrait.unlockCount} 次 · 均次 ${PortraitAnalyzer.formatDurationShort(portrait.avgSessionMs)}",
                accent = 0xFF60A5FA.toInt()
            ).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) } }
        )
        val rollMin = snap.rollingTotalMs / 60_000.0
        val rollColor = when {
            rollMin >= cfg.rollingLimitMinutes -> colorRed
            rollMin >= cfg.rollingLimitMinutes * 0.66 -> colorAmber
            else -> colorGreen
        }
        row1.addView(
            metricTile(
                title = "近${cfg.rollingWindowMinutes}分抖音防卡空隙",
                bigValue = "%.1f / %d分".format(rollMin, cfg.rollingLimitMinutes),
                sub = if (cfg.rollingEnabled) "离开5分不清零 · 超限触发检测" else "半小时检测已关闭",
                accent = rollColor
            ).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) } }
        )
        parent.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lpMatchWrap(topDp = 8)
        }
        val studyMs = portrait.categoryTotalsMs[AppCategory.STUDY] ?: 0L
        val entMs = (portrait.categoryTotalsMs[AppCategory.ENTERTAINMENT] ?: 0L) +
            (portrait.categoryTotalsMs[AppCategory.GAME] ?: 0L)
        row2.addView(
            metricTile(
                title = "${dayLabel}学习 vs 娱乐",
                bigValue = PortraitAnalyzer.formatDurationShort(studyMs),
                sub = "娱乐+游戏 ${PortraitAnalyzer.formatDurationShort(entMs)} · 抖音 ${PortraitAnalyzer.formatDurationShort(portrait.douyinTotalMs)}",
                accent = colorGreen
            ).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) } }
        )
        row2.addView(
            metricTile(
                title = "深夜玩机 (%02d:%02d后)".format(cfg.sleepTargetHour, cfg.sleepTargetMin),
                bigValue = PortraitAnalyzer.formatDurationShort(portrait.lateNightMs),
                sub = "最长单次亮屏 ${PortraitAnalyzer.formatDurationShort(portrait.longestSessionMs)}",
                accent = if (portrait.lateNightMs >= 15 * 60_000L) colorRed else textSecondary
            ).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) } }
        )
        parent.addView(row2)

        // 24 小时玩手机时间画像卡
        val portraitCard = makeCard(LinearLayout.VERTICAL, topDp = 12)
        portraitCard.addView(label("${dayLabel}玩手机时间画像（24 小时分布）", 14.5f, textPrimary, bold = true))

        // 画像标签行
        val tagRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        portrait.portraitTags.take(3).forEach { tag ->
            tagRow.addView(TextView(this).apply {
                text = tag
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.WHITE)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(if (tag.contains("熬夜") || tag.contains("重度") || tag.contains("过长")) 0xFF991B1B.toInt() else bgCardAlt)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
            })
        }
        portraitCard.addView(tagRow)
        portraitCard.addView(label(portrait.summaryText, 12.5f, 0xFFCBD5E1.toInt()).apply {
            setPadding(0, 0, 0, dp(8))
        })

        val hourlyChart = HourlyPortraitChartView(this).apply {
            setData(portrait.hourlyCategoryMs, cfg.sleepTargetHour, cfg.sleepTargetMin)
        }
        portraitCard.addView(hourlyChart)

        // 图例
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        AppCategory.entries.forEach { cat ->
            legend.addView(label("■ ${cat.label}  ", 10.5f, cat.colorInt))
        }
        portraitCard.addView(legend)
        parent.addView(portraitCard)

        // 类别分布条卡
        val splitCard = makeCard(LinearLayout.VERTICAL, topDp = 10)
        splitCard.addView(label("${dayLabel}用机结构分布", 14f, textPrimary, bold = true))
        splitCard.addView(CategorySplitBarView(this).apply {
            setTotals(portrait.categoryTotalsMs)
            layoutParams = lpMatchWrap(topDp = 8, bottomDp = 8)
        })
        val appSum = portrait.categoryTotalsMs.values.sum().coerceAtLeast(1L)
        AppCategory.entries.forEach { cat ->
            val v = portrait.categoryTotalsMs[cat] ?: 0L
            val pct = v * 100.0 / appSum
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(2), 0, dp(2))
            }
            line.addView(label("● ${cat.label}", 12f, cat.colorInt).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            line.addView(label("${PortraitAnalyzer.formatDurationShort(v)} (%.0f%%)".format(pct), 12f, textPrimary))
            splitCard.addView(line)
        }
        parent.addView(splitCard)

        // 近 7 天开屏 & 抖音趋势卡
        val trendCard = makeCard(LinearLayout.VERTICAL, topDp = 10)
        trendCard.addView(label("近 7 天开屏时长与抖音占比", 14f, textPrimary, bold = true))
        trendCard.addView(label("蓝色：总开屏时长   红色：抖音前台时长", 11f, textSecondary).apply {
            setPadding(0, dp(2), 0, dp(6))
        })
        trendCard.addView(SevenDayTrendChartView(this).apply { setDays(sevenDays) })
        parent.addView(trendCard)
    }

    private fun buildPermissionBanner(parent: LinearLayout) {
        val hasA11y = PermissionHelper.isAccessibilityEnabled(this)
        val hasOverlay = PermissionHelper.hasOverlayPermission(this)
        val hasUsage = PermissionHelper.hasUsageStatsPermission(this)
        val hasBattery = PermissionHelper.isIgnoringBatteryOptimizations(this)
        val allReady = hasA11y && hasOverlay && hasUsage && hasBattery

        val card = makeCard(LinearLayout.VERTICAL, topDp = 10)
        if (allReady) {
            card.addView(label("✅ 后台自启、无障碍监控、悬浮形象与系统时长权限均已就绪", 12.5f, colorGreen, bold = true))
            parent.addView(card)
            return
        }

        card.addView(label("权限与自启检查（点右侧一键开启）", 13.5f, colorAmber, bold = true))
        fun addPermRow(name: String, desc: String, ok: Boolean, onFix: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(2))
            }
            val left = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            left.addView(label((if (ok) "✅ " else "⚠️ ") + name, 12.5f, if (ok) colorGreen else textPrimary, bold = !ok))
            left.addView(label(desc, 11f, textSecondary))
            row.addView(left)
            if (!ok) {
                row.addView(actionSmallBtn("去开启", accentCrimson) { onFix() })
            }
            card.addView(row)
        }

        addPermRow("无障碍服务", "监测前台软件与抖音底部学习文案", hasA11y) { PermissionHelper.openAccessibilitySettings(this) }
        addPermRow("悬浮窗权限", "显示始终置顶的 Q 版「时洄」与倒计时遮罩", hasOverlay) { PermissionHelper.openOverlaySettings(this) }
        addPermRow("使用情况访问", "补全系统级开屏与各 App 前台时长排行", hasUsage) { PermissionHelper.openUsageAccessSettings(this) }
        addPermRow("忽略电池优化", "开机自启与防止三星/系统后台杀进程", hasBattery) { PermissionHelper.openBatteryOptimizationSettings(this) }
        parent.addView(card)
    }

    // ─────────────────────────── TAB 1: 应用前台时长排行 ───────────────────────────

    private fun buildAppsUsageTab(parent: LinearLayout) {
        val cfg = runtime.settings
        val customCats = runtime.configStore.loadCustomCategories()

        val daysList = when (appUsageRangeDays) {
            1 -> listOf(
                runtime.usageMerger.buildDayPortrait(
                    0, customCats, cfg.sleepTargetHour, cfg.sleepTargetMin,
                    runtime.liveScreenStartMs, runtime.currentForegroundPkg, runtime.currentAppStartMs
                )
            )
            2 -> listOf(
                runtime.usageMerger.buildDayPortrait(1, customCats, cfg.sleepTargetHour, cfg.sleepTargetMin)
            )
            else -> runtime.usageMerger.buildMultiDaySummary(
                7, customCats, cfg.sleepTargetHour, cfg.sleepTargetMin,
                runtime.liveScreenStartMs, runtime.currentForegroundPkg, runtime.currentAppStartMs
            )
        }

        val mergedScreenMs = daysList.sumOf { it.totalScreenOnMs }
        val mergedUnlocks = daysList.sumOf { it.unlockCount }
        val appMap = LinkedHashMap<String, AppUsageRow>()
        for (d in daysList) {
            for (r in d.topApps) {
                val prev = appMap[r.pkg]
                if (prev == null) {
                    appMap[r.pkg] = r
                } else {
                    appMap[r.pkg] = prev.copy(
                        durationMs = prev.durationMs + r.durationMs,
                        launchCount = prev.launchCount + r.launchCount
                    )
                }
            }
        }
        val allRows = appMap.values.sortedByDescending { it.durationMs }
        val filteredRows = if (selectedAppFilter == null) allRows else allRows.filter { it.category == selectedAppFilter }
        val totalAppMs = allRows.sumOf { it.durationMs }.coerceAtLeast(1L)

        // 顶部摘要与导出
        val topCard = makeCard(LinearLayout.VERTICAL)
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(label("各软件前台使用时长统计", 15.5f, textPrimary, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(actionSmallBtn("导出 CSV", bgCardAlt) { exportCsvReport(allRows, mergedScreenMs) })
        topCard.addView(titleRow)

        val rangeLabel = when (appUsageRangeDays) {
            1 -> "今日"
            2 -> "昨日"
            else -> "近 7 天"
        }
        topCard.addView(
            label(
                "${rangeLabel}开屏 ${PortraitAnalyzer.formatDurationShort(mergedScreenMs)} · 解锁 ${mergedUnlocks} 次 · 共统计 ${allRows.size} 款应用（点击应用可改分类/设监督）",
                11.5f,
                textSecondary
            ).apply { setPadding(0, dp(4), 0, dp(8)) }
        )

        val rangeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rangeRow.addView(pillButton("今日", appUsageRangeDays == 1) { appUsageRangeDays = 1; renderCurrentTab() })
        rangeRow.addView(pillButton("昨日", appUsageRangeDays == 2) { appUsageRangeDays = 2; renderCurrentTab() })
        rangeRow.addView(pillButton("近 7 天", appUsageRangeDays == 7) { appUsageRangeDays = 7; renderCurrentTab() })
        topCard.addView(rangeRow)

        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        catRow.addView(pillButton("全部", selectedAppFilter == null) { selectedAppFilter = null; renderCurrentTab() })
        AppCategory.entries.forEach { cat ->
            catRow.addView(pillButton(cat.label.take(2), selectedAppFilter == cat) {
                selectedAppFilter = cat
                renderCurrentTab()
            })
        }
        topCard.addView(catRow)
        parent.addView(topCard)

        if (!PermissionHelper.hasUsageStatsPermission(this)) {
            val warnCard = makeCard(LinearLayout.HORIZONTAL, topDp = 10).apply { gravity = Gravity.CENTER_VERTICAL }
            warnCard.addView(label("尚未授予「使用情况访问权限」，目前仅显示安装后无障碍捕获的数据。", 12f, colorAmber).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            warnCard.addView(actionSmallBtn("去授权", accentCrimson) { PermissionHelper.openUsageAccessSettings(this) })
            parent.addView(warnCard)
        }

        if (filteredRows.isEmpty()) {
            val emptyCard = makeCard(LinearLayout.VERTICAL, topDp = 10)
            emptyCard.addView(label("该筛选条件下暂无使用记录。", 13f, textSecondary))
            parent.addView(emptyCard)
            return
        }

        val listCard = makeCard(LinearLayout.VERTICAL, topDp = 10)
        val pm = packageManager
        val maxRowMs = filteredRows.first().durationMs.coerceAtLeast(1L)

        filteredRows.take(50).forEachIndexed { idx, row ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { showAppActionDialog(row) }
            }

            // 真实 App 图标（惰性小尺寸）
            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) }
                val drawable = try {
                    pm.getApplicationIcon(row.pkg)
                } catch (_: PackageManager.NameNotFoundException) {
                    getDrawable(R.mipmap.ic_launcher)
                }
                setImageDrawable(drawable)
            }
            item.addView(iconView)

            val center = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val nameRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            nameRow.addView(label(row.label, 13.5f, textPrimary, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val pct = row.durationMs * 100.0 / totalAppMs
            nameRow.addView(label("${PortraitAnalyzer.formatDurationShort(row.durationMs)} (%.0f%%)".format(pct), 12.5f, textPrimary, bold = true))
            center.addView(nameRow)

            val subRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(2), 0, dp(4))
            }
            val guarded = row.pkg in cfg.monitoredPackages
            val tagTxt = buildString {
                append(row.category.label)
                append(" · 启动 ${row.launchCount} 次")
                if (guarded) append(" · [半小时监督中]")
            }
            subRow.addView(label(tagTxt, 11f, if (guarded) colorRed else row.category.colorInt))
            center.addView(subRow)

            val barTrack = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 1000f
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(0xFF252E4A.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5))
            }
            val fillWeight = ((row.durationMs * 1000f) / maxRowMs).coerceIn(25f, 1000f)
            barTrack.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(row.category.colorInt)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(5), fillWeight)
            })
            center.addView(barTrack)

            item.addView(center)
            listCard.addView(item)

            if (idx < filteredRows.take(50).lastIndex) {
                listCard.addView(View(this).apply {
                    setBackgroundColor(0xFF232C48.toInt())
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                })
            }
        }
        parent.addView(listCard)
    }

    private fun showAppActionDialog(row: AppUsageRow) {
        val cfg = runtime.settings
        val isGuarded = row.pkg in cfg.monitoredPackages
        val items = arrayOf(
            "分类改为：学习效率",
            "分类改为：短视频娱乐",
            "分类改为：社交通讯",
            "分类改为：游戏",
            "分类改为：工具其他",
            if (isGuarded) "移出半小时监督名单" else "加入半小时监督名单（按抖音同级监管）"
        )
        AlertDialog.Builder(this)
            .setTitle("${row.label} (${row.pkg})")
            .setItems(items) { _, which ->
                when (which) {
                    in 0..4 -> {
                        runtime.configStore.setCustomCategory(row.pkg, AppCategory.entries[which])
                        Toast.makeText(this, "已将 ${row.label} 归为 ${AppCategory.entries[which].label}", Toast.LENGTH_SHORT).show()
                    }
                    5 -> {
                        val next = cfg.monitoredPackages.toMutableSet()
                        if (isGuarded) next.remove(row.pkg) else next.add(row.pkg)
                        runtime.reloadSettings(cfg.copy(monitoredPackages = next))
                        Toast.makeText(
                            this,
                            if (isGuarded) "已移出监督名单" else "已加入半小时监督名单",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                renderCurrentTab()
            }
            .show()
    }

    private fun exportCsvReport(rows: List<AppUsageRow>, totalScreenMs: Long) {
        try {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "StudyGuard")
            dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())
            val out = File(dir, "phone_usage_$stamp.csv")
            val sb = StringBuilder()
            sb.append('\uFEFF')
            sb.append("应用名称,包名,分类,使用时长(分钟),启动次数,开屏总时长(分钟)\n")
            val screenMin = "%.1f".format(totalScreenMs / 60_000.0)
            for (r in rows) {
                val safeName = r.label.replace(",", " ")
                sb.append("$safeName,${r.pkg},${r.category.label},${"%.2f".format(r.durationMs / 60_000.0)},${r.launchCount},$screenMin\n")
            }
            out.writeText(sb.toString(), Charsets.UTF_8)
            Toast.makeText(this, "已导出：${out.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导出失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ─────────────────────────── TAB 2: 规则与设置 ───────────────────────────

    private fun buildSettingsTab(parent: LinearLayout) {
        val cfg = runtime.settings

        // 1. 抖音 & 半小时防卡空隙设置卡
        val ruleCard = makeCard(LinearLayout.VERTICAL)
        ruleCard.addView(label("半小时连续检测与抖音监督规则", 15f, textPrimary, bold = true))
        ruleCard.addView(label("完整继承 v2.1（20分自由期 + 5分内容窗口），新增 30 分钟滑动窗口防卡 5 分钟空隙。", 11.5f, textSecondary).apply {
            setPadding(0, dp(3), 0, dp(8))
        })

        val swRolling = makeSwitchRow(ruleCard, "启用半小时防卡空隙检测", cfg.rollingEnabled)
        val swStrict = makeSwitchRow(ruleCard, "超 15 分非学习直接 10 秒强退（关闭则先警告+触发5分检测）", cfg.strictRollingExit)

        val edRollingWin = makeNumberRow(ruleCard, "滑动统计窗口（分钟，默认 30）", cfg.rollingWindowMinutes)
        val edRollingLim = makeNumberRow(ruleCard, "窗口内抖音上限（分钟，默认 15）", cfg.rollingLimitMinutes)
        val edFreeMin = makeNumberRow(ruleCard, "单次自由期（分钟，默认 20）", cfg.freePeriodMinutes)
        val edCheckMin = makeNumberRow(ruleCard, "内容检测窗口（分钟，默认 5）", cfg.checkWindowMinutes)
        val edResetMin = makeNumberRow(ruleCard, "离开重置连续计时（分钟，默认 5）", cfg.resetLeaveMinutes)
        val edCountdown = makeNumberRow(ruleCard, "强退倒计时（秒，默认 10）", cfg.forceExitCountdownSec)
        val edSleepHour = makeNumberRow(ruleCard, "深夜熬夜警示小时（0-5，默认 1）", cfg.sleepTargetHour)
        val edSleepMin = makeNumberRow(ruleCard, "深夜熬夜警示分钟（0-59，默认 30）", cfg.sleepTargetMin)

        ruleCard.addView(label("重点监控的短视频/娱乐 App：", 12.5f, textPrimary, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) })
        val appChecks = LinkedHashMap<String, CheckBox>()
        GuardSettings.CANDIDATE_VIDEO_APPS.forEach { (pkg, name) ->
            val cb = CheckBox(this).apply {
                text = "$name ($pkg)"
                setTextColor(0xFFE2E8F0.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                isChecked = pkg in cfg.monitoredPackages
            }
            appChecks[pkg] = cb
            ruleCard.addView(cb)
        }

        ruleCard.addView(label("学习豁免关键词（竖线 | 分隔，识别底部 65%–91% 文案）：", 12.5f, textPrimary, bold = true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })
        val edKeywords = EditText(this).apply {
            setText(cfg.studyKeywords.joinToString("|"))
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(bgCardAlt)
            }
            maxLines = 4
        }
        ruleCard.addView(edKeywords)

        val saveBtn = actionWideBtn("保存全部规则并立即生效", accentCrimson) {
            val selectedPkgs = cfg.monitoredPackages.toMutableSet()
            appChecks.forEach { (pkg, cb) ->
                if (cb.isChecked) selectedPkgs.add(pkg) else selectedPkgs.remove(pkg)
            }
            val parsedKw = edKeywords.text.toString()
                .split("|", ",", "，", "\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { GuardSettings.DEFAULT_STUDY_KEYWORDS }

            val updated = runtime.settings.copy(
                rollingEnabled = swRolling.isChecked,
                strictRollingExit = swStrict.isChecked,
                rollingWindowMinutes = edRollingWin.text.toString().toIntOrNull()?.coerceIn(10, 180) ?: 30,
                rollingLimitMinutes = edRollingLim.text.toString().toIntOrNull()?.coerceIn(1, 120) ?: 15,
                freePeriodMinutes = edFreeMin.text.toString().toIntOrNull()?.coerceIn(1, 120) ?: 20,
                checkWindowMinutes = edCheckMin.text.toString().toIntOrNull()?.coerceIn(1, 30) ?: 5,
                resetLeaveMinutes = edResetMin.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 5,
                forceExitCountdownSec = edCountdown.text.toString().toIntOrNull()?.coerceIn(3, 30) ?: 10,
                sleepTargetHour = edSleepHour.text.toString().toIntOrNull()?.coerceIn(0, 5) ?: 1,
                sleepTargetMin = edSleepMin.text.toString().toIntOrNull()?.coerceIn(0, 59) ?: 30,
                monitoredPackages = selectedPkgs,
                studyKeywords = parsedKw
            )
            runtime.reloadSettings(updated)
            Toast.makeText(this, "规则已保存并实时生效", Toast.LENGTH_SHORT).show()
            renderCurrentTab()
        }
        ruleCard.addView(saveBtn)
        parent.addView(ruleCard)

        // 2. 悬浮 Q 版「时洄」设置卡
        val floatCard = makeCard(LinearLayout.VERTICAL, topDp = 12)
        floatCard.addView(label("悬浮 Q 版形象 · 时洄设置", 15f, textPrimary, bold = true))
        floatCard.addView(label("单击悬浮时洄直达本页面，拖动贴边吸附，长按可暂隐 30 分钟。", 11.5f, textSecondary).apply {
            setPadding(0, dp(3), 0, dp(8))
        })

        val swFloat = makeSwitchRow(floatCard, "始终悬浮在屏幕前方", cfg.floatingEnabled)
        swFloat.setOnCheckedChangeListener { _, checked ->
            if (checked && !PermissionHelper.hasOverlayPermission(this)) {
                PermissionHelper.openOverlaySettings(this)
            }
            runtime.reloadSettings(runtime.settings.copy(floatingEnabled = checked))
            if (checked) runtime.floatingManager.cancelTemporaryHideAndShow()
        }

        val sizeLbl = label("悬浮形象大小：${cfg.floatingSizeDp} dp", 12.5f, textPrimary).apply { setPadding(0, dp(6), 0, dp(2)) }
        floatCard.addView(sizeLbl)
        floatCard.addView(SeekBar(this).apply {
            max = 52 // 44..96
            progress = (cfg.floatingSizeDp - 44).coerceIn(0, 52)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 44 + p
                    sizeLbl.text = "悬浮形象大小：$v dp"
                    if (fromUser) runtime.reloadSettings(runtime.settings.copy(floatingSizeDp = v))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        val alphaPct = (cfg.floatingIdleAlpha * 100).toInt()
        val alphaLbl = label("静止半透明度：$alphaPct%", 12.5f, textPrimary).apply { setPadding(0, dp(6), 0, dp(2)) }
        floatCard.addView(alphaLbl)
        floatCard.addView(SeekBar(this).apply {
            max = 75 // 25..100
            progress = (alphaPct - 25).coerceIn(0, 75)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val pct = 25 + p
                    alphaLbl.text = "静止半透明度：$pct%"
                    if (fromUser) runtime.reloadSettings(runtime.settings.copy(floatingIdleAlpha = pct / 100f))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        val floatBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        floatBtns.addView(actionSmallBtn("重置悬浮位置", bgCardAlt) {
            runtime.floatingManager.cancelTemporaryHideAndShow()
            runtime.floatingManager.resetPositionToDefaultEdge()
            Toast.makeText(this, "时洄已回到右侧默认位置", Toast.LENGTH_SHORT).show()
        })
        floatBtns.addView(actionSmallBtn("预览警告框", 0xFF92400E.toInt()) {
            runtime.floatingManager.showWarningOverlay(
                "预览 · 半小时防卡空隙提醒",
                "这是警告态效果预览（12秒自动消失，点击知道了即可关闭）。"
            )
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(8) } })
        floatBtns.addView(actionSmallBtn("预览强退遮罩", 0xFF991B1B.toInt()) {
            runtime.floatingManager.showForceExitOverlay(
                "预览 · 超标强退倒计时",
                "实际触发时倒计时归零会自动回桌面。本次为 3 秒预览，不会退出。",
                3
            ) {
                Toast.makeText(this, "预览结束", Toast.LENGTH_SHORT).show()
            }
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(8) } })
        floatCard.addView(floatBtns)
        parent.addView(floatCard)

        // 3. 开机自启与系统保活向导（三星 S25 Ultra / Android 通用）
        val bootCard = makeCard(LinearLayout.VERTICAL, topDp = 12)
        bootCard.addView(label("后台自启动与防杀保活向导", 15f, textPrimary, bold = true))
        bootCard.addView(
            label(
                "为保证开机自启且不拖慢其他软件，本程序采用事件驱动 + 静默守护（后台常驻约 15MB 内存、非抖音零轮询）。在三星 OneUI / 国产系统上建议完成以下 3 步：\n" +
                    "1. 开启「无障碍 → 已安装的应用 → 学习监督 · 时洄守护」\n" +
                    "2. 应用电池设为「不受限制」（勿加入深度休眠应用）\n" +
                    "3. 最近任务页长按本应用图标 → 选择「锁定此应用程序」",
                12f,
                0xFFCBD5E1.toInt()
            ).apply { setPadding(0, dp(6), 0, dp(10)) }
        )
        val permRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        permRow.addView(actionSmallBtn("电池不受限", bgCardAlt) { PermissionHelper.openBatteryOptimizationSettings(this) })
        permRow.addView(actionSmallBtn("应用详情", bgCardAlt) { PermissionHelper.openAppDetailsSettings(this) }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(8) }
        })
        permRow.addView(actionSmallBtn("无障碍设置", bgCardAlt) { PermissionHelper.openAccessibilitySettings(this) }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(8) }
        })
        bootCard.addView(permRow)
        parent.addView(bootCard)

        // 4. ntfy 远程上报（兼容原电脑 sync_reports.py）
        val ntfyCard = makeCard(LinearLayout.VERTICAL, topDp = 12)
        ntfyCard.addView(label("电脑端同步上报（兼容原 sync_reports.py）", 14.5f, textPrimary, bold = true))
        ntfyCard.addView(label("可选：开启并保存后，警告或强退会发送应用名、时间、事件类型和近期累计使用时长至 ntfy.sh。公开主题可能被他人读写，请勿使用共享或示例主题。", 12f, textSecondary))
        val swNtfy = makeSwitchRow(ntfyCard, "触发警告/强退时自动推送到 ntfy", cfg.ntfyEnabled)
        val edTopic = EditText(this).apply {
            setText(cfg.ntfyTopic)
            hint = "自定义 Topic（字母、数字、-、_）"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(bgCardAlt)
            }
        }
        ntfyCard.addView(edTopic)
        val ntfyBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        ntfyBtns.addView(actionSmallBtn("保存上报配置", bgCardAlt) {
            val topic = edTopic.text.toString().trim()
            if (swNtfy.isChecked && !GuardSettings.isValidNtfyTopic(topic)) {
                edTopic.error = "请填写有效的自定义主题（1–64 位字母、数字、-、_）"
            } else {
                runtime.reloadSettings(
                    runtime.settings.copy(
                        ntfyEnabled = swNtfy.isChecked,
                        ntfyTopic = topic.takeIf { GuardSettings.isValidNtfyTopic(it) }.orEmpty()
                    )
                )
                edTopic.setText(runtime.settings.ntfyTopic)
                Toast.makeText(this, "上报配置已保存", Toast.LENGTH_SHORT).show()
            }
        })
        ntfyBtns.addView(actionSmallBtn("测试上报", accentCrimson) {
            val topic = edTopic.text.toString().trim()
            val saved = runtime.settings
            if (!swNtfy.isChecked || !saved.ntfyEnabled || topic != saved.ntfyTopic || !GuardSettings.isValidNtfyTopic(topic)) {
                Toast.makeText(this, "请先填写有效主题、开启上报并保存配置", Toast.LENGTH_SHORT).show()
            } else {
                NtfyReporter.reportAsync(saved.ntfyEnabled, saved.ntfyTopic, "TEST", "StudyGuard v${BuildConfig.VERSION_NAME} 手动测试上报正常") { _, msg ->
                    runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                }
            }
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.let { it.marginStart = dp(8) } })
        ntfyCard.addView(ntfyBtns)
        parent.addView(ntfyCard)

        // 5. 最近监督事件日志
        val events = runtime.db.queryRecentGuardEvents(15)
        val logCard = makeCard(LinearLayout.VERTICAL, topDp = 12)
        logCard.addView(label("最近监督触发记录（${events.size} 条）", 14.5f, textPrimary, bold = true))
        if (events.isEmpty()) {
            logCard.addView(label("暂无警告或强退记录，继续保持自律！", 12f, textSecondary).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
            events.forEach { ev ->
                val c = when (ev.eventType) {
                    "FORCE_EXIT" -> colorRed
                    "ROLLING_30M_WARN", "WINDOW_WARN" -> colorAmber
                    else -> colorGreen
                }
                logCard.addView(label("${fmt.format(Date(ev.tsMs))}  [${ev.eventType}]", 11.5f, c, bold = true).apply {
                    setPadding(0, dp(6), 0, dp(1))
                })
                logCard.addView(label(ev.detail, 11.5f, 0xFFCBD5E1.toInt()))
            }
        }
        parent.addView(logCard)
    }

    // ─────────────────────────── UI 辅助构建函数 ───────────────────────────

    private fun makeCard(orientation: Int, topDp: Int = 0): LinearLayout {
        return LinearLayout(this).apply {
            this.orientation = orientation
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(bgCard)
                setStroke(dp(1), strokeCard)
            }
            layoutParams = lpMatchWrap(topDp = topDp)
        }
    }

    private fun metricTile(title: String, bigValue: String, sub: String, accent: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(bgCard)
                setStroke(dp(1), strokeCard)
            }
            addView(label(title, 11.5f, textSecondary))
            addView(label(bigValue, 19f, accent, bold = true).apply { setPadding(0, dp(4), 0, dp(4)) })
            addView(label(sub, 10.5f, 0xFFCBD5E1.toInt()))
        }
    }

    private fun label(text: String, spSize: Float, color: Int, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, spSize)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
    }

    private fun pillButton(text: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(if (selected) Color.WHITE else textSecondary)
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (selected) accentCrimson else bgCardAlt)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun actionSmallBtn(text: String, bgColor: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(bgColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
    }

    private fun actionWideBtn(text: String, bgColor: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(bgColor)
            }
            layoutParams = lpMatchWrap(topDp = 12)
            setOnClickListener { onClick() }
        }
    }

    private fun makeSwitchRow(parent: LinearLayout, title: String, checked: Boolean): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
        }
        row.addView(label(title, 12.5f, textPrimary).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        val sw = Switch(this).apply { isChecked = checked }
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun makeNumberRow(parent: LinearLayout, title: String, value: Int): EditText {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(label(title, 12.5f, 0xFFCBD5E1.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val ed = EditText(this).apply {
            setText(value.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(bgCardAlt)
            }
            layoutParams = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(ed)
        parent.addView(row)
        return ed
    }

    private fun lpMatchWrap(topDp: Int = 0, bottomDp: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(topDp)
            bottomMargin = dp(bottomDp)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
