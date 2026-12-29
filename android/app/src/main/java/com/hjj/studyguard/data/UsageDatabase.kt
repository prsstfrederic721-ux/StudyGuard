package com.hjj.studyguard.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.hjj.studyguard.core.AppCategory
import com.hjj.studyguard.core.ScreenSessionRecord
import com.hjj.studyguard.core.TimeRangeSession

data class GuardEventRecord(
    val tsMs: Long,
    val eventType: String,
    val pkg: String,
    val detail: String
)

/**
 * 极简原生 SQLite 存储（WAL 模式，无 Room/ORM 内存与反射开销）。
 * 自动清理 30 天前数据，数据库常年保持 < 200 KB。
 */
class UsageDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE screen_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_ms INTEGER NOT NULL,
                end_ms INTEGER NOT NULL,
                unlocks INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_screen_range ON screen_sessions(start_ms, end_ms)")

        db.execSQL(
            """
            CREATE TABLE app_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                pkg TEXT NOT NULL,
                label TEXT NOT NULL,
                category TEXT NOT NULL,
                start_ms INTEGER NOT NULL,
                end_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_app_range ON app_sessions(start_ms, end_ms)")

        db.execSQL(
            """
            CREATE TABLE guard_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts_ms INTEGER NOT NULL,
                event_type TEXT NOT NULL,
                pkg TEXT NOT NULL,
                detail TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_guard_ts ON guard_events(ts_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 首次 v3.0 版本号为 1，预留后续增量迁移
    }

    fun insertScreenSession(startMs: Long, endMs: Long, unlocks: Int = 1) {
        if (endMs <= startMs || (endMs - startMs) < 1000L) return
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            put("end_ms", endMs)
            put("unlocks", unlocks.coerceAtLeast(1))
        }
        writableDatabase.insert("screen_sessions", null, cv)
    }

    fun insertAppSession(pkg: String, label: String, category: AppCategory, startMs: Long, endMs: Long) {
        if (pkg.isBlank() || endMs <= startMs || (endMs - startMs) < 1000L) return
        val cv = ContentValues().apply {
            put("pkg", pkg)
            put("label", label.ifBlank { pkg })
            put("category", category.name)
            put("start_ms", startMs)
            put("end_ms", endMs)
        }
        writableDatabase.insert("app_sessions", null, cv)
    }

    fun insertGuardEvent(tsMs: Long, eventType: String, pkg: String, detail: String) {
        val cv = ContentValues().apply {
            put("ts_ms", tsMs)
            put("event_type", eventType)
            put("pkg", pkg)
            put("detail", detail)
        }
        writableDatabase.insert("guard_events", null, cv)
    }

    fun queryScreenSessions(rangeStartMs: Long, rangeEndMs: Long): List<ScreenSessionRecord> {
        val out = ArrayList<ScreenSessionRecord>()
        readableDatabase.rawQuery(
            "SELECT start_ms, end_ms, unlocks FROM screen_sessions WHERE end_ms > ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(rangeStartMs.toString(), rangeEndMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(ScreenSessionRecord(c.getLong(0), c.getLong(1), c.getInt(2)))
            }
        }
        return out
    }

    fun queryAppSessions(
        rangeStartMs: Long,
        rangeEndMs: Long,
        customCategories: Map<String, AppCategory> = emptyMap()
    ): List<TimeRangeSession> {
        val out = ArrayList<TimeRangeSession>()
        readableDatabase.rawQuery(
            "SELECT pkg, label, category, start_ms, end_ms FROM app_sessions WHERE end_ms > ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(rangeStartMs.toString(), rangeEndMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val pkg = c.getString(0)
                val label = c.getString(1)
                val storedCat = runCatching { AppCategory.valueOf(c.getString(2)) }.getOrDefault(AppCategory.OTHER)
                val effectiveCat = customCategories[pkg] ?: storedCat
                out.add(TimeRangeSession(c.getLong(3), c.getLong(4), pkg, label, effectiveCat))
            }
        }
        return out
    }

    fun queryRecentGuardEvents(limit: Int = 30): List<GuardEventRecord> {
        val out = ArrayList<GuardEventRecord>()
        readableDatabase.rawQuery(
            "SELECT ts_ms, event_type, pkg, detail FROM guard_events ORDER BY ts_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(GuardEventRecord(c.getLong(0), c.getString(1), c.getString(2), c.getString(3)))
            }
        }
        return out
    }

    fun pruneOldData(nowMs: Long = System.currentTimeMillis()) {
        val cutoff = nowMs - 30L * 86_400_000L
        val db = writableDatabase
        db.delete("screen_sessions", "end_ms < ?", arrayOf(cutoff.toString()))
        db.delete("app_sessions", "end_ms < ?", arrayOf(cutoff.toString()))
        db.delete("guard_events", "ts_ms < ?", arrayOf(cutoff.toString()))
    }

    companion object {
        private const val DB_NAME = "study_guard_v3.db"
        private const val DB_VERSION = 1
    }
}
