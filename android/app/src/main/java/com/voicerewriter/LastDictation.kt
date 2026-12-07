package com.voicerewriter

import android.content.Context
import java.io.File

/**
 * Remembers the most recent dictation so the user can teach a correction after it
 * auto-inserts (see FixDictationActivity) or undo the last inserted text from the bubble menu.
 * File-backed so it survives the activity finishing and the notification tap relaunching us.
 */
object LastDictation {
    private val WORD_REGEX = Regex("[\\p{L}\\p{N}'’.@/-]+")

    @Volatile private var cached: String? = null
    /** "방금 말 고치기" 재진입용 수정 문장 캐시(Undo용 원본 [cached]와 분리). */
    @Volatile private var fixedCached: String? = null
    @Volatile var lastInsertedPackage: String? = null
        private set
    @Volatile var lastInsertedAtMs: Long = 0L
        private set

    private fun file(context: Context) = File(context.applicationContext.filesDir, "last_dictation.txt")
    private fun fixedFile(context: Context) = File(context.applicationContext.filesDir, "last_dictation_fixed.txt")

    fun set(context: Context, text: String) {
        cached = text
        fixedCached = null
        if (text.isEmpty()) {
            lastInsertedPackage = null
            lastInsertedAtMs = 0L
        }
        runCatching { file(context).writeText(text) }
        runCatching { fixedFile(context).delete() }
    }

    /** 실제로 앱 입력창에 삽입된 텍스트와 대상 패키지·시각을 기록한다. */
    fun recordInserted(context: Context, text: String, packageName: String?, nowMs: Long = System.currentTimeMillis()) {
        cached = text
        fixedCached = null
        lastInsertedPackage = packageName?.takeIf { it.isNotBlank() }
        lastInsertedAtMs = nowMs
        runCatching { file(context).writeText(text) }
        runCatching { fixedFile(context).delete() }
    }

    /** 직전 받아쓰기 텍스트와 삽입 메타데이터를 초기화한다. */
    fun clear(context: Context) {
        cached = ""
        fixedCached = null
        lastInsertedPackage = null
        lastInsertedAtMs = 0L
        runCatching { file(context).writeText("") }
        runCatching { fixedFile(context).delete() }
    }

    fun get(context: Context): String =
        cached ?: runCatching { file(context).readText() }.getOrNull().orEmpty().also { cached = it }

    /**
     * "방금 말 고치기" 화면에 표시할 문장을 반환한다.
     * 이미 수정해 저장한 내역이 있으면 수정본을, 없으면 직전 받아쓰기 원본을 돌려준다.
     */
    fun getForFix(context: Context): String {
        val current = fixedCached
        if (current != null) return current
        val stored = runCatching { fixedFile(context).takeIf { it.exists() }?.readText() }.getOrNull()
        if (stored != null) {
            fixedCached = stored
            return stored
        }
        return get(context)
    }

    /**
     * "방금 말 고치기"에서 사용자가 수정·학습한 문장을 기록한다.
     * 버블 되돌리기(Undo)가 사용하는 원본 삽입 텍스트([get])는 건드리지 않는다.
     */
    fun setFixed(context: Context, text: String) {
        fixedCached = text
        runCatching { fixedFile(context).writeText(text) }
    }

    /** 문장에서 교정 가능한 단어 토큰 목록을 추출한다. */
    internal fun extractWords(text: String): List<String> =
        WORD_REGEX.findAll(text).map { it.value }.toList()

    /**
     * 원문의 공백·문장부호·줄바꿈을 보존한 채 [corrections]에 등록된 단어 토큰만 치환한다.
     */
    internal fun applyWordCorrections(text: String, corrections: Map<String, String>): String {
        if (text.isEmpty() || corrections.isEmpty()) return text
        return WORD_REGEX.replace(text) { match ->
            corrections[match.value] ?: match.value
        }
    }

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
