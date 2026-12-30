package com.hjj.studyguard.core

import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 轻量 ntfy 异步上报器（纯 HttpURLConnection，零 OkHttp/Retrofit 体积开销）。
 * 兼容原电脑端 sync_reports.py 拉取格式。
 */
object NtfyReporter {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sg-ntfy").apply { isDaemon = true }
    }

    fun reportAsync(
        enabled: Boolean,
        topic: String,
        eventTag: String,
        body: String,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        if (!GuardSettings.canReportNtfy(enabled, topic)) {
            onResult?.invoke(false, "上报已关闭或 Topic 无效（请输入自定义主题）")
            return
        }
        executor.execute {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            val payload = "[$ts][$eventTag] $body"
            var conn: HttpURLConnection? = null
            try {
                val url = URL("https://ntfy.sh/${topic.trim()}")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6000
                    readTimeout = 6000
                    doOutput = true
                    setRequestProperty("Title", "StudyGuard v3")
                    setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val ok = code in 200..299
                onResult?.invoke(ok, if (ok) "上报成功 (HTTP $code)" else "上报失败 (HTTP $code)")
            } catch (e: Exception) {
                onResult?.invoke(false, "网络异常: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }
}
