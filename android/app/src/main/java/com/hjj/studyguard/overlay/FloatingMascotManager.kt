package com.hjj.studyguard.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hjj.studyguard.R
import com.hjj.studyguard.core.GuardConfigStore
import com.hjj.studyguard.core.GuardSettings
import com.hjj.studyguard.core.MascotMood
import com.hjj.studyguard.data.PermissionHelper
import com.hjj.studyguard.ui.MainActivity
import kotlin.math.abs

/**
 * 极轻量悬浮 Q 版「时洄」管理器 + 警告横幅 + 10 秒强退遮罩。
 *
 * 性能与内存控制：
 * - 平时仅 1 个轻量 FrameLayout（1 个 ImageView + 1 个按需显示的极小胶囊 TextView）；
 * - 零 60fps 轮询/循环动画，静止 5 秒自动半透明休眠，CPU 占用 0%；
 * - FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL，永不抢占前台应用/输入法/游戏焦点。
 */
class FloatingMascotManager(
    private val context: Context,
    private val configStore: GuardConfigStore
) {
    private val appCtx = context.applicationContext
    private val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mascotView: FrameLayout? = null
    private var mascotImage: ImageView? = null
    private var mascotBadge: TextView? = null
    private var mascotParams: WindowManager.LayoutParams? = null

    private var quickMenuView: LinearLayout? = null
    private var warningView: View? = null
    private var forceExitView: View? = null

    private var currentMood: MascotMood = MascotMood.NORMAL
    private var currentBadgeText: String = ""
    private var temporarilyHiddenUntilMs: Long = 0L
    private var settings: GuardSettings = configStore.load()

    private val dimRunnable = Runnable {
        mascotView?.alpha = settings.floatingIdleAlpha
    }

    private val restoreAfterTempHideRunnable = Runnable {
        temporarilyHiddenUntilMs = 0L
        refreshMascotVisibility()
    }

    private val dismissWarningRunnable = Runnable {
        dismissWarning()
    }

    private var countdownRunnable: Runnable? = null

    fun applySettings(newSettings: GuardSettings) {
        this.settings = newSettings
        mainHandler.post {
            if (!newSettings.floatingEnabled) {
                hideMascot()
            } else {
                if (mascotView != null) {
                    updateMascotSizeAndAlpha()
                } else {
                    refreshMascotVisibility()
                }
            }
        }
    }

    fun isTemporarilyHidden(): Boolean = System.currentTimeMillis() < temporarilyHiddenUntilMs

    fun cancelTemporaryHideAndShow() {
        temporarilyHiddenUntilMs = 0L
        mainHandler.removeCallbacks(restoreAfterTempHideRunnable)
        refreshMascotVisibility()
    }

    fun refreshMascotVisibility() {
        mainHandler.post {
            if (!settings.floatingEnabled || isTemporarilyHidden() || !PermissionHelper.hasOverlayPermission(appCtx)) {
                hideMascotInternal()
                return@post
            }
            if (mascotView == null) {
                attachMascotInternal()
            } else {
                updateMascotVisualInternal()
            }
        }
    }

    fun updateState(mood: MascotMood, badgeText: String) {
        if (mood == currentMood && badgeText == currentBadgeText) return
        currentMood = mood
        currentBadgeText = badgeText
        mainHandler.post {
            if (mascotView != null) {
                updateMascotVisualInternal()
                if (mood != MascotMood.NORMAL) {
                    mascotView?.alpha = 1.0f
                    scheduleAutoDim()
                }
            }
        }
    }

    fun resetPositionToDefaultEdge() {
        configStore.saveFloatingPosition(-1, -1)
        settings = settings.copy(floatingPosX = -1, floatingPosY = -1)
        mainHandler.post {
            val v = mascotView ?: return@post
            val lp = mascotParams ?: return@post
            val dm = appCtx.resources.displayMetrics
            val sizePx = dp(settings.floatingSizeDp)
            lp.x = dm.widthPixels - sizePx - dp(6)
            lp.y = (dm.heightPixels * 0.42f).toInt()
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    fun hideMascot() {
        mainHandler.post { hideMascotInternal() }
    }

    fun destroyAll() {
        mainHandler.post {
            hideMascotInternal()
            dismissQuickMenuInternal()
            dismissWarningInternal()
            dismissForceExitInternal()
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    private fun attachMascotInternal() {
        if (!PermissionHelper.hasOverlayPermission(appCtx)) return
        val dm = appCtx.resources.displayMetrics
        val sizePx = dp(settings.floatingSizeDp)
        val totalHeightPx = sizePx + dp(18)

        val container = FrameLayout(appCtx).apply {
            clipChildren = false
            clipToPadding = false
        }

        val img = ImageView(appCtx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(moodDrawable(currentMood))
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        container.addView(img)

        val badge = TextView(appCtx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(0xD91A2136.toInt())
                setStroke(dp(1), 0xFFC8202A.toInt())
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        }
        container.addView(badge)

        val initX = if (settings.floatingPosX >= 0) {
            settings.floatingPosX.coerceIn(0, (dm.widthPixels - sizePx).coerceAtLeast(0))
        } else {
            dm.widthPixels - sizePx - dp(6)
        }
        val initY = if (settings.floatingPosY >= 0) {
            settings.floatingPosY.coerceIn(dp(36), (dm.heightPixels - totalHeightPx - dp(48)).coerceAtLeast(dp(36)))
        } else {
            (dm.heightPixels * 0.42f).toInt()
        }

        val lp = WindowManager.LayoutParams(
            sizePx + dp(12),
            totalHeightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }

        attachDragAndTapListener(container, lp)

        val added = runCatching { wm.addView(container, lp) }.isSuccess
        if (added) {
            mascotView = container
            mascotImage = img
            mascotBadge = badge
            mascotParams = lp
            updateMascotVisualInternal()
            scheduleAutoDim()
        }
    }

    private fun attachDragAndTapListener(view: View, lp: WindowManager.LayoutParams) {
        val touchSlop = ViewConfiguration.get(appCtx).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressed = false

        val longPressRunnable = Runnable {
            if (!moved) {
                longPressed = true
                showQuickMenuInternal(lp.x, lp.y)
            }
        }

        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dismissQuickMenuInternal()
                    mainHandler.removeCallbacks(dimRunnable)
                    view.alpha = 1.0f
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    longPressed = false
                    mainHandler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        val dm = appCtx.resources.displayMetrics
                        lp.x = (startX + dx).coerceIn(0, (dm.widthPixels - lp.width).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(dp(28), (dm.heightPixels - lp.height - dp(32)).coerceAtLeast(dp(28)))
                        runCatching { wm.updateViewLayout(view, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (moved) {
                        // 轻柔贴靠最近左右边缘并保存坐标
                        val dm = appCtx.resources.displayMetrics
                        val center = lp.x + lp.width / 2
                        lp.x = if (center < dm.widthPixels / 2) dp(4) else (dm.widthPixels - lp.width - dp(4)).coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(view, lp) }
                        configStore.saveFloatingPosition(lp.x, lp.y)
                        settings = settings.copy(floatingPosX = lp.x, floatingPosY = lp.y)
                    } else if (!longPressed && ev.actionMasked == MotionEvent.ACTION_UP) {
                        openMainDashboard()
                    }
                    scheduleAutoDim()
                    true
                }
                else -> false
            }
        }
    }

    private fun updateMascotSizeAndAlpha() {
        val v = mascotView ?: return
        val img = mascotImage ?: return
        val lp = mascotParams ?: return
        val sizePx = dp(settings.floatingSizeDp)
        img.layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lp.width = sizePx + dp(12)
        lp.height = sizePx + dp(18)
        runCatching { wm.updateViewLayout(v, lp) }
        scheduleAutoDim()
    }

    private fun updateMascotVisualInternal() {
        mascotImage?.setImageResource(moodDrawable(currentMood))
        val badge = mascotBadge ?: return
        if (currentBadgeText.isBlank()) {
            badge.visibility = View.GONE
        } else {
            badge.text = currentBadgeText
            val strokeColor = when (currentMood) {
                MascotMood.STRICT -> 0xFFEF4444.toInt()
                MascotMood.WARN -> 0xFFF59E0B.toInt()
                MascotMood.NORMAL -> 0xFF34D399.toInt()
            }
            (badge.background as? GradientDrawable)?.setStroke(dp(1), strokeColor)
            badge.visibility = View.VISIBLE
        }
    }

    private fun scheduleAutoDim() {
        mainHandler.removeCallbacks(dimRunnable)
        mainHandler.postDelayed(dimRunnable, 5000L)
    }

    private fun hideMascotInternal() {
        mainHandler.removeCallbacks(dimRunnable)
        dismissQuickMenuInternal()
        mascotView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        mascotView = null
        mascotImage = null
        mascotBadge = null
        mascotParams = null
    }

    private fun showQuickMenuInternal(anchorX: Int, anchorY: Int) {
        dismissQuickMenuInternal()
        if (!PermissionHelper.hasOverlayPermission(appCtx)) return
        val dm = appCtx.resources.displayMetrics

        val box = LinearLayout(appCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xF0151B2E.toInt())
                setStroke(dp(1), 0xFF334155.toInt())
            }
        }

        fun addMenuBtn(text: String, color: Int, onClick: () -> Unit) {
            val tv = TextView(appCtx).apply {
                this.text = text
                setTextColor(color)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                setOnClickListener {
                    dismissQuickMenuInternal()
                    onClick()
                }
            }
            box.addView(tv)
        }

        addMenuBtn("打开数据与设置", Color.WHITE) { openMainDashboard() }
        addMenuBtn("暂隐悬浮 30 分钟", 0xFFF59E0B.toInt()) {
            temporarilyHiddenUntilMs = System.currentTimeMillis() + 30 * 60_000L
            hideMascotInternal()
            mainHandler.removeCallbacks(restoreAfterTempHideRunnable)
            mainHandler.postDelayed(restoreAfterTempHideRunnable, 30 * 60_000L)
        }
        addMenuBtn("取消", 0xFF94A3B8.toInt()) { }

        val menuW = dp(144)
        val xPos = if (anchorX > dm.widthPixels / 2) {
            (anchorX - menuW - dp(6)).coerceAtLeast(dp(8))
        } else {
            (anchorX + dp(settings.floatingSizeDp) + dp(12)).coerceAtMost(dm.widthPixels - menuW - dp(8))
        }

        val lp = WindowManager.LayoutParams(
            menuW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPos
            y = anchorY.coerceIn(dp(48), dm.heightPixels - dp(180))
        }

        box.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                dismissQuickMenuInternal()
                true
            } else false
        }

        if (runCatching { wm.addView(box, lp) }.isSuccess) {
            quickMenuView = box
        }
    }

    private fun dismissQuickMenuInternal() {
        quickMenuView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        quickMenuView = null
    }

    /**
     * 顶部/居中轻量警告卡（时洄警告态，不卡死前台，12 秒自动消失或一键回主面板）。
     */
    fun showWarningOverlay(title: String, message: String) {
        mainHandler.post {
            dismissWarningInternal()
            if (!PermissionHelper.hasOverlayPermission(appCtx)) return@post

            val card = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(0xF5181F34.toInt())
                    setStroke(dp(1), 0xFFF59E0B.toInt())
                }
            }

            val avatar = ImageView(appCtx).apply {
                setImageResource(R.drawable.chibi_warn)
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                    marginEnd = dp(10)
                }
            }
            card.addView(avatar)

            val right = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            right.addView(TextView(appCtx).apply {
                text = title
                setTextColor(0xFFFBBF24.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.DEFAULT_BOLD
            })

            right.addView(TextView(appCtx).apply {
                text = message
                setTextColor(0xFFE2E8F0.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, dp(4), 0, dp(8))
            })

            val btnRow = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnOk = TextView(appCtx).apply {
                text = "知道了"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(0xFFC8202A.toInt())
                }
                setOnClickListener { dismissWarningInternal() }
            }
            val btnStat = TextView(appCtx).apply {
                text = "看数据画像"
                setTextColor(0xFF93C5FD.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                setOnClickListener {
                    dismissWarningInternal()
                    openMainDashboard()
                }
            }
            btnRow.addView(btnOk)
            btnRow.addView(btnStat)
            right.addView(btnRow)
            card.addView(right)

            val dm = appCtx.resources.displayMetrics
            val lp = WindowManager.LayoutParams(
                (dm.widthPixels * 0.92f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(48)
            }

            if (runCatching { wm.addView(card, lp) }.isSuccess) {
                warningView = card
                mainHandler.removeCallbacks(dismissWarningRunnable)
                mainHandler.postDelayed(dismissWarningRunnable, 12_000L)
            }
        }
    }

    fun dismissWarning() {
        mainHandler.post { dismissWarningInternal() }
    }

    private fun dismissWarningInternal() {
        mainHandler.removeCallbacks(dismissWarningRunnable)
        warningView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        warningView = null
    }

    /**
     * 继承 v2.1 无跳过按钮 10 秒倒计时强制回桌面遮罩（时洄超标态）。
     */
    fun showForceExitOverlay(
        title: String,
        message: String,
        countdownSec: Int,
        onForceExitNow: () -> Unit
    ) {
        mainHandler.post {
            dismissWarningInternal()
            dismissForceExitInternal()
            if (!PermissionHelper.hasOverlayPermission(appCtx)) {
                onForceExitNow()
                return@post
            }

            val root = FrameLayout(appCtx).apply {
                setBackgroundColor(0xD80A0E1A.toInt())
            }

            val card = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22), dp(22), dp(22), dp(20))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(0xFF161D30.toInt())
                    setStroke(dp(2), 0xFFC8202A.toInt())
                }
                layoutParams = FrameLayout.LayoutParams(
                    (appCtx.resources.displayMetrics.widthPixels * 0.86f).toInt(),
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }

            card.addView(ImageView(appCtx).apply {
                setImageResource(R.drawable.chibi_strict)
                layoutParams = LinearLayout.LayoutParams(dp(112), dp(112))
            })

            card.addView(TextView(appCtx).apply {
                text = title
                setTextColor(0xFFFCA5A5.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(6))
            })

            card.addView(TextView(appCtx).apply {
                text = message
                setTextColor(0xFFE2E8F0.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(14))
            })

            val countTv = TextView(appCtx).apply {
                text = "${countdownSec} 秒后自动返回桌面"
                setTextColor(0xFFEF4444.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(16))
            }
            card.addView(countTv)

            val homeBtn = TextView(appCtx).apply {
                text = "立刻返回桌面"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(28), dp(11), dp(28), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(0xFFC8202A.toInt())
                }
                setOnClickListener {
                    dismissForceExitInternal()
                    onForceExitNow()
                }
            }
            card.addView(homeBtn)
            root.addView(card)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            if (runCatching { wm.addView(root, lp) }.isSuccess) {
                forceExitView = root
                var left = countdownSec.coerceAtLeast(1)
                val ticker = object : Runnable {
                    override fun run() {
                        if (forceExitView == null) return
                        if (left <= 0) {
                            dismissForceExitInternal()
                            onForceExitNow()
                        } else {
                            countTv.text = "$left 秒后自动返回桌面"
                            left--
                            mainHandler.postDelayed(this, 1000L)
                        }
                    }
                }
                countdownRunnable = ticker
                mainHandler.post(ticker)
            } else {
                onForceExitNow()
            }
        }
    }

    private fun dismissForceExitInternal() {
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        forceExitView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        forceExitView = null
    }

    fun openMainDashboard() {
        val intent = Intent(appCtx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { appCtx.startActivity(intent) }
    }

    private fun moodDrawable(mood: MascotMood): Int = when (mood) {
        MascotMood.NORMAL -> R.drawable.chibi_normal
        MascotMood.WARN -> R.drawable.chibi_warn
        MascotMood.STRICT -> R.drawable.chibi_strict
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), appCtx.resources.displayMetrics).toInt()
}
