package com.voicerewriter

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Append-only log of completed dictations plus cumulative stat counters, backing
 * the Home screen (stat band + "Recent" feed). Self-contained: the feed lives in a
 * JSONL file capped to the most recent entries, while all-time totals (words, time
 * saved, streak, accept/on-device rates) live in SharedPreferences so they survive
 * pruning. Nothing is written when the user turns history off.
 */
data class DictationEntry(
    val id: String,
    val timestamp: Long,
    val appPackage: String,
    val appLabel: String,
    val durationSec: Int,
    val words: Int,
    val accepted: Boolean,   // inserted without an edit
    val onDevice: Boolean,   // speech recognized on-device
    val before: String,      // raw transcript
    val after: String,       // text inserted
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("ts", timestamp)
        .put("pkg", appPackage).put("app", appLabel)
        .put("dur", durationSec).put("words", words)
        .put("accepted", accepted).put("onDevice", onDevice)
        .put("before", before).put("after", after)

    companion object {
        fun fromJson(o: JSONObject) = DictationEntry(
            id = o.optString("id"),
            timestamp = o.optLong("ts"),
            appPackage = o.optString("pkg"),
            appLabel = o.optString("app"),
            durationSec = o.optInt("dur"),
            words = o.optInt("words"),
            accepted = o.optBoolean("accepted", true),
            onDevice = o.optBoolean("onDevice", true),
            before = o.optString("before"),
            after = o.optString("after"),
        )
    }
}

/** All-time totals, derived independently of the (capped) feed. */
data class DictationStats(
    val totalWords: Long,
    val timeSavedMinutes: Double,
    val streakDays: Int,
    val acceptRate: Int,   // 0..100, -1 = no data
    val onDeviceRate: Int, // 0..100, -1 = no data
)

object DictationHistory {
    private const val PREFS = "dictation_history"
    private const val FILE = "dictation_history.jsonl"
    internal const val MAX_ENTRIES = 500

    // Time-saved model: typing ~40 wpm vs effective speaking ~150 wpm.
    private const val TYPING_WPM = 40.0
    private const val SPEAKING_WPM = 150.0

    /** JSONL 파일 읽기/쓰기 직렬화 락. */
    private val fileLock = Any()

    private val WHITESPACE_RE = Regex("\\s+")
    private val DAY_KEY_FMT = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

    /** 파일 경로별 인메모리 캐시(lastModified + length 검증으로 외부/테스트 파일 변경 시 자동 무효화). */
    private data class CachedHistory(
        val lastModified: Long,
        val length: Long,
        val entries: List<DictationEntry>,
        val rawLines: List<String>,
    )

    private const val MAX_CACHE_FILES = 8
    private val cache = object : LinkedHashMap<String, CachedHistory>(MAX_CACHE_FILES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedHistory>?): Boolean =
            size > MAX_CACHE_FILES
    }

    private fun cacheKey(f: File): String = runCatching { f.canonicalPath }.getOrElse { f.absolutePath }

    private fun dayFormat(): SimpleDateFormat = DAY_KEY_FMT.get()!!.apply {
        timeZone = TimeZone.getDefault()
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun file(c: Context) = File(c.applicationContext.filesDir, FILE)
    private fun dayKey(ts: Long) = dayFormat().format(Date(ts))

    /** 임시 파일에 기록 후 renameTo로 원자적 교체한다. */
    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    fun keepHistory(c: Context): Boolean = prefs(c).getBoolean("keep", true)

    fun setKeepHistory(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("keep", on).apply()
    }

    /** Record a finished dictation. No-op (except counters stay untouched) when history is off. */
    fun record(c: Context, entry: DictationEntry) {
        // Counters track all-time value even if the feed itself is disabled? No — when the
        // user opts out we record nothing at all, matching the "nothing saved to disk" promise.
        if (!keepHistory(c)) return
        bumpCounters(c, entry)
        recordToFile(file(c), entry)
    }

    /** Newest-first feed entries. */
    fun all(c: Context): List<DictationEntry> = readAllFromFile(file(c))

    fun delete(c: Context, id: String) = deleteFromFile(file(c), id)

    /**
     * Replace the kept text of one entry (found by [id]), recomputing its word count.
     * Used when the user corrects a past dictation from the Recent feed. The all-time
     * counters in SharedPreferences are left untouched — they were tallied at record
     * time and shouldn't shift on a later edit.
     */
    fun update(c: Context, id: String, newAfter: String) = updateInFile(file(c), id, newAfter)

    /** 파일에서 캐시 또는 디스크로 (엔트리, 원시 JSONL 줄)을 로드한다. 호출부에서 [fileLock]을 보유해야 한다. */
    private fun loadLocked(f: File): CachedHistory? {
        val key = cacheKey(f)
        if (!f.exists()) {
            cache.remove(key)
            return null
        }
        val lm = f.lastModified()
        val len = f.length()
        cache[key]?.let { hit ->
            if (hit.lastModified == lm && hit.length == len) return hit
        }
        val rawLines = runCatching { f.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        // 한 줄이 손상돼도 나머지 기록을 잃지 않도록 줄별 파싱을 격리한다.
        val entries = rawLines.mapNotNull { line ->
            runCatching { DictationEntry.fromJson(JSONObject(line)) }.getOrNull()
        }
        return CachedHistory(lm, len, entries, rawLines).also { cache[key] = it }
    }

    internal fun recordToFile(f: File, entry: DictationEntry, maxEntries: Int = MAX_ENTRIES) {
        synchronized(fileLock) {
            runCatching {
                val cur = loadLocked(f)
                val existingLines = cur?.rawLines ?: emptyList()
                val existingEntries = cur?.entries ?: emptyList()
                val newLine = entry.toJson().toString()
                val trimmedLines = (listOf(newLine) + existingLines).take(maxEntries)
                writeAtomically(f, trimmedLines.joinToString("\n"))
                val trimmedEntries = if (existingLines.size == existingEntries.size) {
                    (listOf(entry) + existingEntries).take(maxEntries)
                } else {
                    trimmedLines.mapNotNull { line ->
                        runCatching { DictationEntry.fromJson(JSONObject(line)) }.getOrNull()
                    }
                }
                cache[cacheKey(f)] = CachedHistory(f.lastModified(), f.length(), trimmedEntries, trimmedLines)
            }
        }
    }

    internal fun readAllFromFile(f: File): List<DictationEntry> = synchronized(fileLock) {
        loadLocked(f)?.entries ?: emptyList()
    }

    internal fun deleteFromFile(f: File, id: String) {
        synchronized(fileLock) {
            val cur = loadLocked(f) ?: return
            runCatching {
                val keptLines = cur.rawLines.filter { runCatching { JSONObject(it).optString("id") }.getOrNull() != id }
                writeAtomically(f, keptLines.joinToString("\n"))
                val keptEntries = cur.entries.filterNot { it.id == id }
                cache[cacheKey(f)] = CachedHistory(f.lastModified(), f.length(), keptEntries, keptLines)
            }
        }
    }

    internal fun updateInFile(f: File, id: String, newAfter: String) {
        synchronized(fileLock) {
            val cur = loadLocked(f) ?: return
            runCatching {
                val newWords = newAfter.trim().split(WHITESPACE_RE).count { it.isNotBlank() }
                val updatedLines = cur.rawLines.map { line ->
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: return@map line
                    if (o.optString("id") != id) return@map line
                    DictationEntry.fromJson(o).copy(
                        after = newAfter,
                        words = newWords,
                    ).toJson().toString()
                }
                writeAtomically(f, updatedLines.joinToString("\n"))
                val updatedEntries = cur.entries.map { e ->
                    if (e.id == id) e.copy(after = newAfter, words = newWords) else e
                }
                cache[cacheKey(f)] = CachedHistory(f.lastModified(), f.length(), updatedEntries, updatedLines)
            }
        }
    }

    /** Clear the feed (counters are left intact — all-time totals shouldn't reset on a feed clear). */
    fun clearFeed(c: Context) {
        synchronized(fileLock) {
            val f = file(c)
            runCatching { f.delete() }
            runCatching { File(c.applicationContext.filesDir, "$FILE.tmp").delete() }
            cache.remove(cacheKey(f))
        }
    }

    /** 기록 보관 설정(keep)은 유지하고 누적 통계 카운터만 초기화한다. */
    fun clearStats(c: Context) {
        prefs(c).edit()
            .remove("count")
            .remove("words")
            .remove("accepted")
            .remove("ondevice")
            .remove("streak")
            .remove("lastDay")
            .apply()
    }

    fun stats(c: Context): DictationStats {
        val p = prefs(c)
        val total = p.getInt("count", 0)
        val words = p.getLong("words", 0L)
        val saved = words * (1.0 / TYPING_WPM - 1.0 / SPEAKING_WPM)
        val accept = if (total > 0) Math.round(p.getInt("accepted", 0) * 100.0 / total).toInt() else -1
        val onDev = if (total > 0) Math.round(p.getInt("ondevice", 0) * 100.0 / total).toInt() else -1
        return DictationStats(words, saved, p.getInt("streak", 0), accept, onDev)
    }

    private fun bumpCounters(c: Context, e: DictationEntry) {
        val p = prefs(c)
        val ed = p.edit()
        ed.putInt("count", p.getInt("count", 0) + 1)
        ed.putLong("words", p.getLong("words", 0L) + e.words)
        if (e.accepted) ed.putInt("accepted", p.getInt("accepted", 0) + 1)
        if (e.onDevice) ed.putInt("ondevice", p.getInt("ondevice", 0) + 1)

        // Streak: consecutive calendar days with at least one dictation.
        val today = dayKey(e.timestamp)
        val lastDay = p.getString("lastDay", null)
        if (lastDay != today) {
            val streak = p.getInt("streak", 0)
            ed.putInt("streak", if (lastDay != null && isYesterday(lastDay, today)) streak + 1 else 1)
            ed.putString("lastDay", today)
        } else if (p.getInt("streak", 0) == 0) {
            ed.putInt("streak", 1)
            ed.putString("lastDay", today)
        }
        ed.apply()
    }

    private fun isYesterday(prev: String, today: String): Boolean = runCatching {
        val fmt = dayFormat()
        val cal = Calendar.getInstance().apply { time = fmt.parse(today)!! }
        cal.add(Calendar.DAY_OF_YEAR, -1)
        fmt.format(cal.time) == prev
    }.getOrDefault(false)
}
