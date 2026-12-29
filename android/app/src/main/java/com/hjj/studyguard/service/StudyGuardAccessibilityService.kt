package com.hjj.studyguard.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hjj.studyguard.core.DouyinGuardEngine

/**
 * 极轻量事件驱动无障碍服务：
 * 1. TYPE_WINDOW_STATE_CHANGED：O(1) 记录前台包名切换，几乎零耗时；
 * 2. TYPE_WINDOW_CONTENT_CHANGED：非受监控短视频 App 直接 1 行返回！
 *    仅在抖音等受监控 App 内、且节流 >= 3 秒时，读取底部 65%–91% 屏幕区域文案判断学习/娱乐。
 */
class StudyGuardAccessibilityService : AccessibilityService() {

    private var lastContentScanMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val rt = GuardRuntime.get(this)
        rt.registerAccessibility(this)
        GuardForegroundService.ensureRunning(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString() ?: return
        val rt = GuardRuntime.get(this)

        when (ev.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                rt.onForegroundAppChanged(pkg)
                if (rt.isPackageMonitored(pkg)) {
                    scanBottomStudyTextThrottled(rt, force = true)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // 核心性能护栏：非受监控软件直接返回，绝不遍历任何其他应用的节点树！
                if (!rt.isPackageMonitored(pkg)) return
                scanBottomStudyTextThrottled(rt, force = false)
            }
        }
    }

    private fun scanBottomStudyTextThrottled(rt: GuardRuntime, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastContentScanMs) < CONTENT_SCAN_INTERVAL_MS) return
        lastContentScanMs = now

        val root = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        } ?: return

        val screenH = resources.displayMetrics.heightPixels
        val yMin = (screenH * 0.65f).toInt()
        val yMax = (screenH * 0.91f).toInt()
        val texts = ArrayList<String>(16)
        val visited = intArrayOf(0)
        val rect = Rect()

        collectBottomTexts(root, yMin, yMax, rect, texts, visited, depth = 0)

        val keywords = rt.settings.studyKeywords
        val matched = keywords.firstOrNull { kw ->
            val clean = kw.trim()
            clean.isNotEmpty() && texts.any { it.contains(clean, ignoreCase = true) }
        }
        val isStudy = matched != null || DouyinGuardEngine.matchesStudyContent(texts, keywords)
        rt.onMonitoredContentScanned(isStudy, matched ?: "")
    }

    private fun collectBottomTexts(
        node: AccessibilityNodeInfo,
        yMin: Int,
        yMax: Int,
        rect: Rect,
        out: MutableList<String>,
        visited: IntArray,
        depth: Int
    ) {
        if (depth > MAX_TREE_DEPTH || visited[0] >= MAX_VISITED_NODES) return
        visited[0]++

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!text.isNullOrEmpty() || !desc.isNullOrEmpty()) {
            node.getBoundsInScreen(rect)
            val midY = (rect.top + rect.bottom) / 2
            if (midY in yMin..yMax) {
                if (!text.isNullOrEmpty() && text.length <= 160) out.add(text)
                if (!desc.isNullOrEmpty() && desc.length <= 160 && desc != text) out.add(desc)
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] >= MAX_VISITED_NODES) break
            val child = node.getChild(i) ?: continue
            collectBottomTexts(child, yMin, yMax, rect, out, visited, depth + 1)
        }
    }

    fun performGoHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    override fun onInterrupt() {
        // 无障碍中断时不崩溃，保持状态
    }

    override fun onUnbind(intent: Intent?): Boolean {
        GuardRuntime.get(this).registerAccessibility(null)
        return super.onUnbind(intent)
    }

    companion object {
        private const val CONTENT_SCAN_INTERVAL_MS = 3000L
        private const val MAX_TREE_DEPTH = 12
        private const val MAX_VISITED_NODES = 120
    }
}
