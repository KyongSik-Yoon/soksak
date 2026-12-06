package com.voicerewriter

import android.content.Context
import java.io.File

/**
 * Remembers the most recent dictation so the user can teach a correction after it
 * auto-inserts (see FixDictationActivity) or undo the last inserted text from the bubble menu.
 * File-backed so it survives the activity finishing and the notification tap relaunching us.
 */
object LastDictation {
    @Volatile private var cached: String? = null
    @Volatile var lastInsertedPackage: String? = null
        private set
    @Volatile var lastInsertedAtMs: Long = 0L
        private set

    private fun file(context: Context) = File(context.applicationContext.filesDir, "last_dictation.txt")

    fun set(context: Context, text: String) {
        cached = text
        if (text.isEmpty()) {
            lastInsertedPackage = null
            lastInsertedAtMs = 0L
        }
        runCatching { file(context).writeText(text) }
    }

    /** 실제로 앱 입력창에 삽입된 텍스트와 대상 패키지·시각을 기록한다. */
    fun recordInserted(context: Context, text: String, packageName: String?, nowMs: Long = System.currentTimeMillis()) {
        cached = text
        lastInsertedPackage = packageName?.takeIf { it.isNotBlank() }
        lastInsertedAtMs = nowMs
        runCatching { file(context).writeText(text) }
    }

    /** 직전 받아쓰기 텍스트와 삽입 메타데이터를 초기화한다. */
    fun clear(context: Context) {
        cached = ""
        lastInsertedPackage = null
        lastInsertedAtMs = 0L
        runCatching { file(context).writeText("") }
    }

    fun get(context: Context): String =
        cached ?: runCatching { file(context).readText() }.getOrNull().orEmpty().also { cached = it }

    /**
     * [fieldText]에서 직전 삽입된 [expectedText]를 제거한 (새 텍스트, 커서 위치)를 반환한다.
     * 삽입 시 앞에 붙인 단일 공백도 함께 정리하며, 대상 문자열을 찾지 못하면 null을 반환한다.
     */
    fun removeInserted(fieldText: String, expectedText: String): Pair<String, Int>? {
        if (fieldText.isEmpty() || expectedText.isBlank()) return null
        val target = when {
            fieldText.endsWith(expectedText) -> expectedText
            fieldText.contains(expectedText) -> expectedText
            else -> {
                val trimmed = expectedText.trim()
                if (trimmed.isNotEmpty() && fieldText.contains(trimmed)) trimmed else return null
            }
        }
        val idx = fieldText.lastIndexOf(target)
        if (idx < 0) return null
        var start = idx
        var end = idx + target.length
        if (start > 0 && fieldText[start - 1] == ' ') {
            start -= 1
        } else if (start == 0 && end < fieldText.length && fieldText[end] == ' ') {
            end += 1
        }
        val updated = fieldText.substring(0, start) + fieldText.substring(end)
        return updated to start
    }
}
