package com.voicerewriter.textproc

/**
 * Drops the two kinds of Whisper output that are not what was said:
 *
 *  1. **Prompt echo.** On a near-empty clip Whisper copies the end of its prompt. With the
 *     default Style example, Small ACFT turned a 1s clip into "정리한 다음 Claude Code로 테스트
 *     돌려줘." (seen in Compare, 2026-11-09). Output that is just a piece of the Style example or
 *     the glossary is dropped.
 *  2. **Stock phrases** from Whisper's training data (TV news, YouTube outros) that come out of
 *     silence or noise: "이 시각 세계였습니다." (Turbo on the same clip), "시청해 주셔서 감사합니다".
 *     Sentences made only of these are removed; real words around them stay.
 */
object HallucinationFilter {
    /** Shorter echoes ("네.", "확인") are too likely to be real speech that also appears in the prompt. */
    private const val MIN_ECHO_CHARS = 6
    private val SENTENCE_RE = Regex("""[^.!?。]+[.!?。]*""")

    private val STOCK = listOf(
        "이 시각 세계였습니다",
        "시청해 주셔서 감사합니다",
        "시청해주셔서 감사합니다",
        "구독과 좋아요",
        "구독 좋아요",
        "좋아요와 구독",
        "다음 영상에서 만나요",
        "다음 시간에 만나요",
        "mbc 뉴스",
        "kbs 뉴스",
        "sbs 뉴스",
        "ytn 뉴스",
        "자막 제공",
        "자막은 설정에서",
        "한글자막",
        "thank you for watching",
        "thanks for watching",
        "please subscribe",
        "subtitles by",
    ).map(::norm)

    /**
     * [promptParts]: Whisper에 전달한 스타일 예시·용어집 등 프롬프트 조각.
     * [previousText]: 스트리밍 직전 청크 텍스트(앞 문장 끝 에코 환각 제거용).
     */
    fun clean(text: String, vararg promptParts: String?, previousText: String = ""): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        // 에코 비교 대상(프롬프트·직전 문장)은 문장 루프 밖에서 1회만 정규화한다.
        val echoSources = buildList(promptParts.size + 1) {
            for (part in promptParts) {
                if (!part.isNullOrBlank()) {
                    val normalized = norm(part)
                    if (normalized.length >= MIN_ECHO_CHARS) add(normalized)
                }
            }
            if (previousText.isNotBlank()) {
                val normalized = norm(previousText)
                if (normalized.length >= MIN_ECHO_CHARS) add(normalized)
            }
        }
        val normWhole = norm(t)
        if (normWhole.length >= MIN_ECHO_CHARS && echoSources.any { it.contains(normWhole) }) return ""
        val sentences = splitSentences(t)
        val kept = sentences.filterNot { s ->
            norm(s).let { n -> n.isNotEmpty() && isMostlyStock(n) }
        }.toMutableList()
        // 정상 문장 뒤에 프롬프트/직전 문장 조각이 에코로 붙은 경우 끝 에코 문장만 제거한다.
        while (kept.isNotEmpty()) {
            val lastNorm = norm(kept.last())
            if (lastNorm.length >= MIN_ECHO_CHARS && echoSources.any { it.contains(lastNorm) }) {
                kept.removeAt(kept.lastIndex)
            } else {
                break
            }
        }
        // Untouched text goes back as it was ("3.5 버전" must not become "3. 5 버전").
        return if (kept.size == sentences.size) t else kept.joinToString(" ").trim()
    }

    internal fun isEcho(text: String, source: String?): Boolean {
        if (source.isNullOrBlank()) return false
        val n = norm(text)
        return n.length >= MIN_ECHO_CHARS && norm(source).contains(n)
    }

    /** The sentence is a stock phrase plus at most a few characters (a name, "MBC 뉴스 김철수입니다"). */
    private fun isMostlyStock(n: String): Boolean {
        var hit = 0
        for (stock in STOCK) {
            if (stock.length > hit && n.contains(stock)) hit = stock.length
        }
        return hit > 0 && n.length - hit <= 8
    }

    internal fun splitSentences(t: String): List<String> =
        SENTENCE_RE.findAll(t).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()

    /** Lowercase, letters and digits only — spacing and punctuation differ between runs. */
    internal fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }
}
