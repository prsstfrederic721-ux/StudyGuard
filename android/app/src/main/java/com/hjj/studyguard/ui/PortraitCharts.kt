package com.hjj.studyguard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import com.hjj.studyguard.core.AppCategory
import com.hjj.studyguard.core.DayPortrait
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极轻量 24 小时玩手机时间画像堆叠柱状图（原生 Canvas 绘制，零第三方图表库开销）。
 */
class HourlyPortraitChartView(context: Context) : View(context) {
    private var hourly: Array<LongArray> = Array(24) { LongArray(AppCategory.entries.size) }
    private var sleepTargetFloatHour: Float = 1.5f

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF28324E.toInt()
        strokeWidth = dp(1f)
    }
    private val sleepLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCB91C1C.toInt()
        strokeWidth = dp(1.2f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        textSize = sp(10f)
    }
    private val rect = RectF()

    fun setData(hourlyData: Array<LongArray>, sleepHour: Int, sleepMin: Int) {
        this.hourly = hourlyData
        this.sleepTargetFloatHour = sleepHour + sleepMin / 60f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = dp(176f).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = dp(30f)
        val padR = dp(8f)
        val padT = dp(14f)
        val padB = dp(24f)
        val chartW = (w - padL - padR).coerceAtLeast(1f)
        val chartH = (h - padT - padB).coerceAtLeast(1f)

        var maxMin = 15f
        for (hr in 0..23) {
            val totalMin = hourly[hr].sum() / 60_000f
            if (totalMin > maxMin) maxMin = totalMin
        }
        val ceilMax = when {
            maxMin <= 20f -> 20f
            maxMin <= 30f -> 30f
            maxMin <= 45f -> 45f
            else -> 60f
        }

        // 水平参考线
        val steps = 3
        textPaint.textAlign = Paint.Align.RIGHT
        for (i in 0..steps) {
            val frac = i.toFloat() / steps
            val y = padT + chartH * (1f - frac)
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            val labelMin = (ceilMax * frac).toInt()
            canvas.drawText("${labelMin}m", padL - dp(4f), y + dp(3.5f), textPaint)
        }

        // 深夜入睡警示虚线（如 01:30）
        if (sleepTargetFloatHour in 0f..6f) {
            val sx = padL + (sleepTargetFloatHour / 24f) * chartW
            canvas.drawLine(sx, padT, sx, padT + chartH, sleepLinePaint)
        }

        val slotW = chartW / 24f
        val barW = (slotW * 0.64f).coerceAtLeast(dp(3f))
        val catOrder = arrayOf(
            AppCategory.STUDY,
            AppCategory.SOCIAL,
            AppCategory.OTHER,
            AppCategory.GAME,
            AppCategory.ENTERTAINMENT
        )

        for (hr in 0..23) {
            val cx = padL + slotW * hr + (slotW - barW) / 2f
            var curTop = padT + chartH
            for (cat in catOrder) {
                val mins = hourly[hr][cat.ordinal] / 60_000f
                if (mins <= 0.05f) continue
                val segH = ((mins / ceilMax) * chartH).coerceAtLeast(dp(1.5f))
                val nextTop = (curTop - segH).coerceAtLeast(padT)
                barPaint.color = cat.colorInt
                rect.set(cx, nextTop, cx + barW, curTop)
                canvas.drawRoundRect(rect, dp(2f), dp(2f), barPaint)
                curTop = nextTop
            }
        }

        // X 轴小时刻度
        textPaint.textAlign = Paint.Align.CENTER
        val marks = intArrayOf(0, 4, 8, 12, 16, 20, 23)
        for (m in marks) {
            val x = padL + slotW * m + slotW / 2f
            canvas.drawText("%02d".format(m), x, h - dp(6f), textPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}

/**
 * 极轻量 7 天开屏时长与抖音时长对比柱状图。
 */
class SevenDayTrendChartView(context: Context) : View(context) {
    private var days: List<DayPortrait> = emptyList()
    private val totalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3B82F6.toInt() }
    private val douyinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEF4444.toInt() }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF28324E.toInt()
        strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        textSize = sp(10f)
        textAlign = Paint.Align.CENTER
    }
    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        textSize = sp(9.5f)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val fmt = SimpleDateFormat("M/d", Locale.CHINA)

    fun setDays(list: List<DayPortrait>) {
        days = list
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(148f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (days.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        val padH = dp(12f)
        val padT = dp(20f)
        val padB = dp(24f)
        val chartW = (w - padH * 2).coerceAtLeast(1f)
        val chartH = (h - padT - padB).coerceAtLeast(1f)

        canvas.drawLine(padH, padT + chartH, w - padH, padT + chartH, gridPaint)

        var maxMs = 60 * 60_000L
        for (d in days) {
            if (d.totalScreenOnMs > maxMs) maxMs = d.totalScreenOnMs
        }

        val slotW = chartW / days.size
        val barW = (slotW * 0.48f).coerceAtMost(dp(26f))
        for (i in days.indices) {
            val d = days[i]
            val cx = padH + slotW * i + slotW / 2f
            val totalH = (d.totalScreenOnMs.toFloat() / maxMs) * chartH
            val topY = padT + chartH - totalH

            rect.set(cx - barW / 2f, topY, cx + barW / 2f, padT + chartH)
            canvas.drawRoundRect(rect, dp(4f), dp(4f), totalPaint)

            if (d.douyinTotalMs > 0L) {
                val dyH = ((d.douyinTotalMs.toFloat() / maxMs) * chartH).coerceAtMost(totalH)
                rect.set(cx - barW / 2f, padT + chartH - dyH, cx + barW / 2f, padT + chartH)
                canvas.drawRoundRect(rect, dp(4f), dp(4f), douyinPaint)
            }

            val hours = d.totalScreenOnMs / 3_600_000f
            val lbl = if (hours >= 1f) "%.1fh".format(hours) else "${d.totalScreenOnMs / 60_000L}m"
            canvas.drawText(lbl, cx, topY - dp(5f), valPaint)

            val dateLbl = if (i == days.lastIndex) "今日" else fmt.format(Date(d.dayStartMs))
            canvas.drawText(dateLbl, cx, h - dp(6f), textPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}

/**
 * 水平类别占比色条。
 */
class CategorySplitBarView(context: Context) : View(context) {
    private var totals: Map<AppCategory, Long> = emptyMap()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setTotals(map: Map<AppCategory, Long>) {
        totals = map
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(12f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val sum = totals.values.sum()
        if (sum <= 0L) {
            paint.color = 0xFF252E4A.toInt()
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
            return
        }
        var curX = 0f
        for (cat in AppCategory.entries) {
            val v = totals[cat] ?: 0L
            if (v <= 0L) continue
            val segW = (v.toFloat() / sum) * w
            paint.color = cat.colorInt
            rect.set(curX, 0f, curX + segW, h)
            canvas.drawRect(rect, paint)
            curX += segW
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
