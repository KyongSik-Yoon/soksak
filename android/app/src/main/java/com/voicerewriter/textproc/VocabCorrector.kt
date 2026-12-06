package com.voicerewriter.textproc

import kotlin.math.abs
import kotlin.math.max

/**
 * Snaps mis-transcribed names/terms back to their canonical spelling using a
 * personal vocabulary. Runs on the raw STT transcript. Pure and
 * deterministic so it's JVM-testable and never hallucinates outside the list.
 *
 * Matching, conservative by design:
 *  - Exact alias/canonical match (case-insensitive, whole word) -> always replace.
 *  - Fuzzy match -> Soundex phonetic equality + small edit distance, gated against
 *    common English words and short tokens, so "right"/"to"/"one" are never touched.
 */
object VocabCorrector {

    private const val FUZZY_THRESHOLD = 0.84
    private const val MIN_FUZZY_LEN = 4
    private const val MIN_HANGUL_FUZZY_LEN = 3
    private const val MAX_INDEX_CACHE = 4

    /** 단어장 엔트리에서 사전 컴파일된 타깃(토큰·자모·Soundex 사전 계산 포함). */
    private class CompiledTarget(
        val order: Int,
        val replacement: String,
        val replacementStartsUpper: Boolean,
        val tokens: Array<String>,
        val tokenAllHangul: BooleanArray,
        val tokenHasLatin: BooleanArray,
        val tokenJamo: Array<String?>,
        val tokenSoundex: Array<String?>,
        val fuzzy: Boolean,
        val lastHasHangul: Boolean,
        val lastAllHangul: Boolean,
        val lastJamo: String?,
    )

    /** 단어장 스냅샷별 컴파일 인덱스(비근사 타깃은 O(1) HashMap으로 즉시 조회). */
    private class CompiledIndex(
        val exactSingle: HashMap<String, MutableList<CompiledTarget>>,
        val exactMultiByFirst: HashMap<String, MutableList<CompiledTarget>>,
        val exactHangulParticle: HashMap<String, MutableList<CompiledTarget>>,
        val fuzzyTargets: List<CompiledTarget>,
    )

    private class Tok(
        val norm: String,
        val start: Int,
        val end: Int,
        val hasHangul: Boolean,
        val allHangul: Boolean,
        val hasLatin: Boolean,
        val isCommonWord: Boolean,
        val isHindiFunction: Boolean,
    ) {
        private var jamoComputed = false
        private var cachedJamo: String? = null
        private var soundexComputed = false
        private var cachedSoundex: String? = null

        fun jamo(): String {
            if (!jamoComputed) {
                cachedJamo = decomposeHangulJamo(norm)
                jamoComputed = true
            }
            return cachedJamo!!
        }

        fun soundexCode(): String {
            if (!soundexComputed) {
                cachedSoundex = soundex(norm)
                soundexComputed = true
            }
            return cachedSoundex!!
        }
    }

    private data class Hit(
        val start: Int,
        val end: Int,
        val replacement: String,
        val score: Double,
        val span: Int,
        val order: Int,
        val tokStart: Int,
    )

    private val indexCacheLock = Any()
    private val indexCache = object : LinkedHashMap<List<VocabEntry>, CompiledIndex>(MAX_INDEX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<VocabEntry>, CompiledIndex>?): Boolean =
            size > MAX_INDEX_CACHE
    }

    private fun compiledIndex(vocab: List<VocabEntry>): CompiledIndex {
        synchronized(indexCacheLock) {
            indexCache[vocab]?.let { return it }
        }
        val built = buildIndex(vocab)
        synchronized(indexCacheLock) {
            indexCache[vocab.toList()] = built
        }
        return built
    }

    private fun buildIndex(vocab: List<VocabEntry>): CompiledIndex {
        data class RawTarget(val replacement: String, val tokens: List<String>, val fuzzy: Boolean)

        val rawTargets = ArrayList<RawTarget>(vocab.size * 2)
        for (e in vocab) {
            // Snippets expand to their text; names correct to the canonical spelling.
            val replacement = if (e.isSnippet) e.expansion!!.trim() else e.canonical.trim()
            if (replacement.isEmpty()) continue
            // Fuzzy matching only applies to entries that carry an explicit mis-hearing
            // alias (typed by the user, or recorded by learn-from-edits). A bare canonical
            // with no alias — every contact import — matches EXACTLY only, so the 600+
            // noisy contacts can't phonetically grab ordinary words (Check→Chachi,
            // Gate→Gita, mishearing→Masi). Contacts still bias Whisper via biasPrompt().
            val fuzzy = !e.isSnippet && e.aliases.isNotEmpty()
            for (phrase in e.matchPhrases()) {
                // 입력과 동일한 토크나이저로 타깃을 분해해 기호 결합·한영 혼합 별칭을 일관되게 매칭한다.
                val ptoks = tokenize(phrase).map { it.norm }
                if (ptoks.isNotEmpty()) rawTargets.add(RawTarget(replacement, ptoks, fuzzy = fuzzy))
            }
        }
        rawTargets.sortByDescending { it.tokens.size }

        val exactSingle = HashMap<String, MutableList<CompiledTarget>>()
        val exactMultiByFirst = HashMap<String, MutableList<CompiledTarget>>()
        val exactHangulParticle = HashMap<String, MutableList<CompiledTarget>>()
        val fuzzyTargets = ArrayList<CompiledTarget>()

        for ((order, raw) in rawTargets.withIndex()) {
            val n = raw.tokens.size
            val arr = raw.tokens.toTypedArray()
            val allHangul = BooleanArray(n)
            val hasLatin = BooleanArray(n)
            val jamo = arrayOfNulls<String>(n)
            val sdx = arrayOfNulls<String>(n)
            for (k in 0 until n) {
                val tok = arr[k]
                val ah = tok.all(::isHangul)
                allHangul[k] = ah
                val hl = !ah && tok.any { it in 'a'..'z' }
                hasLatin[k] = hl
                if (raw.fuzzy) {
                    if (ah && tok.length >= MIN_HANGUL_FUZZY_LEN) jamo[k] = decomposeHangulJamo(tok)
                    if (hl && tok.length >= MIN_FUZZY_LEN) sdx[k] = soundex(tok)
                }
            }
            val lastTok = arr[n - 1]
            val lastAllH = allHangul[n - 1]
            val lastHasH = lastAllH || lastTok.any(::isHangul)
            val compiled = CompiledTarget(
                order = order,
                replacement = raw.replacement,
                replacementStartsUpper = raw.replacement[0].isUpperCase(),
                tokens = arr,
                tokenAllHangul = allHangul,
                tokenHasLatin = hasLatin,
                tokenJamo = jamo,
                tokenSoundex = sdx,
                fuzzy = raw.fuzzy,
                lastHasHangul = lastHasH,
                lastAllHangul = lastAllH,
                lastJamo = jamo[n - 1],
            )
            if (raw.fuzzy) {
                fuzzyTargets.add(compiled)
            } else {
                if (n == 1) {
                    exactSingle.getOrPut(arr[0]) { ArrayList(2) }.add(compiled)
                } else {
                    exactMultiByFirst.getOrPut(arr[0]) { ArrayList(2) }.add(compiled)
                }
                if (lastHasH) {
                    exactHangulParticle.getOrPut(lastTok) { ArrayList(2) }.add(compiled)
                }
            }
        }
        return CompiledIndex(exactSingle, exactMultiByFirst, exactHangulParticle, fuzzyTargets)
    }

    /**
     * A compact glossary string to bias Whisper's decoding (initial_prompt). Only
     * canonical spellings — never aliases (those are mishearings we don't want
     * emitted). Capped to stay within Whisper's prompt-token budget (~224 tokens).
     * 320 chars: a mostly-Latin tech glossary is ~4 chars/token, so this still leaves room
     * for Hangul entries (1-3 tokens a syllable) — 200 cut a typical dev word list in half.
     */
    fun biasPrompt(vocab: List<VocabEntry>, maxChars: Int = 320, packageName: String? = null): String {
        if (vocab.isEmpty()) return ""
        val sb = StringBuilder("Glossary: ")
        val nonSnippets = vocab.filter { !it.isSnippet }
        // 패키지 컨텍스트가 주어지면 앱 카테고리(코드/메신저·메일/일반)에 맞춰 앞순위로 정렬한다.
        val ranked = if (packageName != null) {
            AppContext.prioritizeForContext(nonSnippets, packageName)
        } else {
            // Names only. Priority for the capped budget: terms the user actually had to correct
            // (learnedAliases — proven mishearings) first, then manual, then imported contacts.
            nonSnippets.sortedWith(
                compareByDescending<VocabEntry> { it.learnedAliases.isNotEmpty() }.thenBy { it.source != "manual" },
            )
        }
        for (e in ranked) {
            val c = e.canonical.trim()
            if (c.isEmpty()) continue
            if (sb.length + c.length + 2 > maxChars) break
            if (!sb.endsWith(": ")) sb.append(", ")
            sb.append(c)
        }
        return if (sb.endsWith(": ")) "" else sb.append(".").toString()
    }

    /**
     * [guardRomanizedHindi] protects romanized Hindi function words from being rewritten at all.
     *
     * It exists because a short learned entry can hijack a similar-sounding word, and on
     * romanized Hindi that is ruinous rather than merely wrong. Measured 2026-10-06 against
     * this author's own 708-entry vocab: learned entries `mean` (alias "Mani"), `by` (alias
     * "back"), `honey` (alias "home") and `home` ate `main`, `mein`, `bhai`, `hoon` and `thik`
     * — five of the commonest words in the language. Some went phonetically (Soundex cannot
     * tell `main` from `mean`) and one by an exact alias, so guarding only the fuzzy path was
     * not enough. The same clips through whisper.cpp with no vocab were clean, which is how we
     * know the corrector and not the model was doing the damage.
     *
     * A length floor was tried first and rejected: it protected the function words but stopped
     * correcting short *names*, so "Sam aur Mama" became "Samp aur maama" — landing the cost on
     * exactly what vocab correction is for. Length was only ever a proxy. This names the words
     * instead, which lets `srshti` -> `Srushti` and `Samp` -> `Sam` both work.
     *
     * Single tokens only: a deliberate multi-word phrase is not going to collide by accident,
     * and exempting them keeps snippet triggers working.
     *
     * It also restricts single-token corrections to *proper nouns* — a replacement starting
     * with a capital. The stoplist alone could not be enough, because it can only name
     * spellings we have seen: the recogniser emitted `mani` for `main`, which is not a word in
     * any list, and the exact alias `Mani` -> `mean` fired on it. The two rules cover each
     * other. Naming the words catches the common case robustly; requiring a proper noun catches
     * every mis-spelling of them we have not thought of, because rewriting a romanized Hindi
     * word into a lowercase English one is wrong almost by definition, while rewriting it into
     * a name is the entire point of the feature.
     */
    fun correct(text: String, vocab: List<VocabEntry>, guardRomanizedHindi: Boolean = false): String {
        if (text.isBlank() || vocab.isEmpty()) return text
        val toks = tokenize(text)
        if (toks.isEmpty()) return text

        val index = compiledIndex(vocab)
        val hits = ArrayList<Hit>()

        // 1) 비근사 타깃(연락처·스니펫·별칭 없는 용어)은 O(1) 해시 조회로 처리한다.
        val hasExactParticles = index.exactHangulParticle.isNotEmpty()
        for (i in toks.indices) {
            val tok = toks[i]
            if (!tok.isCommonWord) {
                index.exactSingle[tok.norm]?.let { list ->
                    for (t in list) {
                        if (guardRomanizedHindi && (tok.isHindiFunction || !t.replacementStartsUpper)) continue
                        hits.add(Hit(tok.start, tok.end, t.replacement, 1.0, 1, t.order, i))
                    }
                }
            }
            index.exactMultiByFirst[tok.norm]?.let { list ->
                for (t in list) {
                    val span = t.tokens.size
                    if (i + span > toks.size) continue
                    var allMatch = true
                    for (k in 1 until span) {
                        if (toks[i + k].norm != t.tokens[k]) {
                            allMatch = false
                            break
                        }
                    }
                    if (allMatch) {
                        hits.add(Hit(tok.start, toks[i + span - 1].end, t.replacement, 1.0, span, t.order, i))
                    }
                }
            }
            if (hasExactParticles && tok.hasHangul) {
                val lastNorm = tok.norm
                fun matchExactParticleStem(stem: String) {
                    val list = index.exactHangulParticle[stem] ?: return
                    for (t in list) {
                        val span = t.tokens.size
                        val startIdx = i - (span - 1)
                        if (startIdx < 0) continue
                        if (guardRomanizedHindi && span == 1 && (toks[startIdx].isHindiFunction || !t.replacementStartsUpper)) {
                            continue
                        }
                        var prefixMatch = true
                        for (k in 0 until span - 1) {
                            if (toks[startIdx + k].norm != t.tokens[k]) {
                                prefixMatch = false
                                break
                            }
                        }
                        if (prefixMatch) {
                            hits.add(Hit(toks[startIdx].start, tok.start + stem.length, t.replacement, 1.0, span, t.order, startIdx))
                        }
                    }
                }
                for (p in KOREAN_PARTICLES) {
                    if (lastNorm.length > p.length && lastNorm.endsWith(p)) {
                        matchExactParticleStem(lastNorm.substring(0, lastNorm.length - p.length))
                    }
                }
                for (idx in 1 until lastNorm.length) {
                    if (lastNorm[idx] in KOREAN_HADA_STARTS) {
                        val rest = lastNorm.substring(idx)
                        if (rest !in KOREAN_PARTICLES) {
                            matchExactParticleStem(lastNorm.substring(0, idx))
                        }
                    }
                }
            }
        }

        // 2) 명시적 별칭이 있는 근사 타깃만 윈도우 스캔(리스트 할당 없이 직접 인덱스 비교).
        for (t in index.fuzzyTargets) {
            val span = t.tokens.size
            if (span > toks.size) continue
            if (guardRomanizedHindi && span == 1 && !t.replacementStartsUpper) continue
            var i = 0
            val limit = toks.size - span
            while (i <= limit) {
                if (guardRomanizedHindi && span == 1 && toks[i].isHindiFunction) {
                    i++; continue
                }
                // Korean particle first: a long alias plus a one-syllable particle is close
                // enough to pass the fuzzy test, which would swallow the particle with it.
                val particle = particleHit(toks, i, span, t)
                if (particle != null) { hits.add(particle); i++; continue }
                val score = matchScore(toks, i, span, t)
                if (score >= FUZZY_THRESHOLD) {
                    hits.add(Hit(toks[i].start, toks[i + span - 1].end, t.replacement, score, span, t.order, i))
                }
                i++
            }
        }
        if (hits.isEmpty()) return text

        // Greedy: prefer higher score, then longer span; preserve target/position tie-break order.
        hits.sortWith(
            compareByDescending<Hit> { it.score }
                .thenByDescending { it.span }
                .thenBy { it.order }
                .thenBy { it.tokStart },
        )
        val taken = ArrayList<Hit>()
        for (h in hits) {
            if (taken.none { it.start < h.end && h.start < it.end }) taken.add(h)
        }
        taken.sortByDescending { it.start } // apply right-to-left so offsets stay valid

        val sb = StringBuilder(text)
        for (h in taken) sb.replace(h.start, h.end, h.replacement)
        return sb.toString()
    }

    // ---- matching ----

    /** 0..1 similarity of an input window to a target phrase (token-wise, 리스트 할당 없음). */
    private fun matchScore(toks: List<Tok>, offset: Int, span: Int, t: CompiledTarget): Double {
        // A single token that's a common English word is never a vocab match — even
        // exactly — so a contact named "Will"/"Mark" can't corrupt "i will mark it".
        // Multi-word phrases (deliberate snippets/aliases) are exempt.
        if (span == 1 && toks[offset].isCommonWord) return 0.0
        var allExact = true
        for (k in 0 until span) {
            if (toks[offset + k].norm != t.tokens[k]) {
                allExact = false
                break
            }
        }
        if (allExact) return 1.0 // exact alias/canonical
        if (!t.fuzzy) return 0.0
        var sum = 0.0
        for (k in 0 until span) {
            val a = toks[offset + k]
            val b = t.tokens[k]
            if (a.norm == b) { sum += 1.0; continue }
            val s = tokenFuzzyScore(a, t, k)
            if (s < FUZZY_THRESHOLD) return 0.0
            sum += s
        }
        return sum / span
    }

    /** 단일 토큰 간 근사 유사도(0..1). 한글은 자모(NFD) 분해 거리, 영문은 편집 거리 + Soundex를 사용한다. */
    private fun tokenFuzzyScore(a: Tok, t: CompiledTarget, k: Int): Double {
        val b = t.tokens[k]
        if (a.allHangul && t.tokenAllHangul[k]) {
            // 짧은 1~2음절 한글 오치환 방지 가드 유지
            if (a.norm.length < MIN_HANGUL_FUZZY_LEN || b.length < MIN_HANGUL_FUZZY_LEN) return 0.0
            val jb = t.tokenJamo[k] ?: return 0.0
            return hangulJamoSimilarityPrecomputed(a.jamo(), jb)
        }
        // Guard: don't fuzzy-correct common words or short tokens.
        if (a.isCommonWord || a.norm.length < MIN_FUZZY_LEN || b.length < MIN_FUZZY_LEN) return 0.0
        val maxLen = max(a.norm.length, b.length)
        val lenDiff = abs(a.norm.length - b.length)
        // Soundex only reads Latin letters; for Hangul both sides code to "0000" and the
        // bonus would make any two same-length Korean words look alike.
        val soundexMatch = a.hasLatin && t.tokenHasLatin[k] && a.soundexCode() == t.tokenSoundex[k]
        // 길이 차만으로 임계값(0.84)에 도달할 수 없는 쌍은 Levenshtein 계산 전에 조기 차단한다.
        val maxAllowedDiff = if (soundexMatch) maxLen * 0.54 else maxLen * (1.0 - FUZZY_THRESHOLD) + 1e-9
        if (lenDiff > maxAllowedDiff) return 0.0
        val dist = levenshtein(a.norm, b)
        val editSim = 1.0 - dist.toDouble() / maxLen
        return if (soundexMatch) 0.7 + 0.3 * editSim else editSim
    }

    /** 사전 분해된 자모 시퀀스 간 유사도(길이 차 조기 차단 포함). */
    private fun hangulJamoSimilarityPrecomputed(ja: String, jb: String): Double {
        val maxLen = max(ja.length, jb.length)
        if (maxLen == 0) return 1.0
        if (abs(ja.length - jb.length) > maxLen * (1.0 - FUZZY_THRESHOLD) + 1e-9) return 0.0
        return 1.0 - levenshtein(ja, jb).toDouble() / maxLen
    }

    /**
     * 입력과 단어장 타깃에 공통으로 사용하는 토크나이저.
     * - 한글([가-힣])과 비한글(영문·숫자·개발 용어 기호) 경계에서 분리해 "README에", "Next.js를", "클로드Code"를 일관되게 처리한다.
     * - 내부 기호(. / _ ' ’ -)와 접미 기호(+ #)를 결합해 Next.js, whisper.cpp, C++, CI/CD, gpt-4o, k8s-prod를 단일 토큰으로 유지한다.
     * - 문장 끝 마침표·쉼표·괄호 등 일반 구두점은 토큰 경계에서 제외한다.
     */
    private fun tokenize(text: String): List<Tok> {
        val out = ArrayList<Tok>()
        val n = text.length
        var i = 0
        while (i < n) {
            val c = text[i]
            when {
                isHangul(c) -> {
                    val start = i
                    while (i < n && isHangul(text[i])) i++
                    out.add(
                        Tok(
                            norm = text.substring(start, i),
                            start = start,
                            end = i,
                            hasHangul = true,
                            allHangul = true,
                            hasLatin = false,
                            isCommonWord = false,
                            isHindiFunction = false,
                        ),
                    )
                }
                isNonHangulWordChar(c) -> {
                    val start = i
                    while (i < n) {
                        val cur = text[i]
                        if (isNonHangulWordChar(cur)) {
                            i++
                        } else if (cur in "./_'’-" && i + 1 < n && isNonHangulWordChar(text[i + 1])) {
                            i++
                        } else if (cur in "+#") {
                            i++
                        } else {
                            break
                        }
                    }
                    val norm = text.substring(start, i).lowercase()
                    out.add(
                        Tok(
                            norm = norm,
                            start = start,
                            end = i,
                            hasHangul = false,
                            allHangul = false,
                            hasLatin = norm.any { it in 'a'..'z' },
                            isCommonWord = norm in COMMON_WORDS,
                            isHindiFunction = norm in HINDI_FUNCTION_WORDS,
                        ),
                    )
                }
                else -> i++
            }
        }
        return out
    }

    private fun isHangul(c: Char) = c in '가'..'힣'
    private fun isNonHangulWordChar(c: Char) = c.isLetterOrDigit() && !isHangul(c)

    /**
     * 한글 음절을 초성·중성·종성(NFD 자모) 시퀀스로 분해한다.
     * 현대 한국어 발음에서 합류된 모음(ㅔ/ㅐ, ㅖ/ㅒ)을 정규화해 "실내로" vs "실레로" 같은 발음 오인식을 근사 매칭한다.
     */
    internal fun decomposeHangulJamo(s: String): String {
        val sb = StringBuilder(s.length * 3)
        for (c in s) {
            if (isHangul(c)) {
                val code = c.code - 0xAC00
                val cho = code / 588
                val jung = (code % 588) / 28
                val jong = code % 28
                val normJung = when (jung) {
                    5 -> 1 // ㅔ -> ㅐ
                    7 -> 3 // ㅖ -> ㅒ
                    else -> jung
                }
                sb.append((0x1100 + cho).toChar())
                sb.append((0x1161 + normJung).toChar())
                if (jong != 0) sb.append((0x11A7 + jong).toChar())
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    /** 자모 분해 기반 편집 거리. */
    internal fun jamoEditDistance(a: String, b: String): Int =
        levenshtein(decomposeHangulJamo(a), decomposeHangulJamo(b))

    /** 자모 분해 기반 유사도(0..1). */
    internal fun hangulJamoSimilarity(a: String, b: String): Double {
        val ja = decomposeHangulJamo(a)
        val jb = decomposeHangulJamo(b)
        val maxLen = max(ja.length, jb.length)
        if (maxLen == 0) return 1.0
        return 1.0 - levenshtein(ja, jb).toDouble() / maxLen
    }

    // ---- phonetics / distance ----

    /** Classic Soundex (first letter + 3 digits). Good enough for name matching. */
    fun soundex(s: String): String {
        val up = s.uppercase().filter { it in 'A'..'Z' }
        if (up.isEmpty()) return "0000"
        fun code(c: Char): Char = when (c) {
            'B', 'F', 'P', 'V' -> '1'
            'C', 'G', 'J', 'K', 'Q', 'S', 'X', 'Z' -> '2'
            'D', 'T' -> '3'
            'L' -> '4'
            'M', 'N' -> '5'
            'R' -> '6'
            else -> '0' // vowels + H,W,Y
        }
        val sb = StringBuilder().append(up[0])
        var prev = code(up[0])
        for (i in 1 until up.length) {
            val c = code(up[i])
            if (c != '0' && c != prev) sb.append(c)
            // H and W don't reset the "previous code" gate; vowels do.
            if (up[i] != 'H' && up[i] != 'W') prev = c
            if (sb.length >= 4) break
        }
        return (sb.toString() + "000").substring(0, 4)
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val cur = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
        }
        return dp[b.length]
    }

    /**
     * Frequent words we never match as a single-token vocab term. Includes common
     * English words AND words that double as first names ("Will", "Mark", "Rose"),
     * so importing such contacts can't corrupt ordinary speech.
     */
    private val COMMON_WORDS = setOf(
        "the", "and", "for", "are", "you", "your", "with", "this", "that", "have",
        "from", "they", "what", "when", "will", "would", "there", "their", "right",
        "write", "here", "hear", "one", "two", "ten", "now", "not", "but", "can",
        "all", "any", "out", "our", "was", "his", "her", "him", "she", "who", "how",
        "why", "yes", "let", "set", "get", "got", "see", "way", "day", "new", "use",
        "make", "like", "just", "need", "want", "into", "over", "then", "than",
        // common English words that are also names
        "mark", "rose", "grace", "hope", "bill", "art", "max", "ray", "dawn", "jack",
        "drew", "rich", "faith", "joy", "may", "june", "guy", "frank", "grant", "page",
        "lane", "reed", "hunter", "chase", "cash", "dale", "rob", "bob", "sunny", "victor",
    )

    /**
     * Romanized Hindi function words, never matched as a single-token vocab term.
     *
     * The same job [COMMON_WORDS] does for English, for the other language in the sentence.
     * Hinglish has no standard orthography, so the frequent variants are all listed rather
     * than normalized — `hoon`/`hun`/`hu`, `yeh`/`ye`/`yah`, `nahi`/`nahin` are all current.
     * Only consulted when the caller asks (see `guardRomanizedHindi`), so English dictation
     * is unaffected.
     */
    /**
     * Korean glues particles and verb endings onto the word: an alias "워크트리" never matches
     * the token "워크트리를" exactly, so the commonest case in Korean dictation — an English
     * term heard as Hangul, then used in a sentence — slipped through. Match when every token
     * is exact except the last, which is the alias followed by a particle or a 하다 ending,
     * and replace only the alias part: "워크트리를" -> "worktree를", "커밋해줘" -> "commit해줘".
     * Exact only (no fuzzy), and only for Hangul aliases, so English text is unaffected.
     */
    private fun particleHit(toks: List<Tok>, offset: Int, span: Int, t: CompiledTarget): Hit? {
        if (!t.lastHasHangul) return null
        val last = toks[offset + span - 1]
        if (!last.hasHangul) return null
        val lastAlias = t.tokens[span - 1]
        for (k in 0 until span - 1) if (toks[offset + k].norm != t.tokens[k]) return null
        if (last.norm.length > lastAlias.length && last.norm.startsWith(lastAlias)) {
            val rest = last.norm.substring(lastAlias.length)
            if (rest in KOREAN_PARTICLES || rest[0] in KOREAN_HADA_STARTS) {
                return Hit(toks[offset].start, last.start + lastAlias.length, t.replacement, 1.0, span, t.order, offset)
            }
        }
        // 명시적 별칭이 있는 한글 타깃에 조사가 붙은 발음 오인식("실레로가" -> "Silero가")도 자모 근사로 교정한다.
        if (!t.fuzzy || !t.lastAllHangul || !last.allHangul) return null
        val targetJamo = t.lastJamo ?: return null
        for (p in KOREAN_PARTICLES_BY_LEN) {
            if (last.norm.length <= p.length || !last.norm.endsWith(p)) continue
            val stemLen = last.norm.length - p.length
            if (stemLen < MIN_HANGUL_FUZZY_LEN) continue
            val stem = last.norm.substring(0, stemLen)
            val score = hangulJamoSimilarityPrecomputed(decomposeHangulJamo(stem), targetJamo)
            if (score >= FUZZY_THRESHOLD) {
                return Hit(toks[offset].start, last.start + stemLen, t.replacement, score, span, t.order, offset)
            }
        }
        return null
    }

    private val KOREAN_PARTICLES = setOf(
        "은", "는", "이", "가", "을", "를", "의", "에", "에서", "에게", "한테", "께", "으로", "로",
        "와", "과", "도", "만", "랑", "이랑", "까지", "부터", "처럼", "보다", "이나", "나", "이든", "든",
        "이라", "라", "이라고", "라고", "이란", "란", "이야", "야", "이에요", "예요", "이다", "다",
        "에도", "에는", "으로는", "로는", "에서는", "에서도", "으로도", "로도", "들", "들을", "들이", "들은",
        "이랑은", "만은", "이고", "고", "인데", "인", "인지", "이면", "면",
    )

    private val KOREAN_PARTICLES_BY_LEN = KOREAN_PARTICLES.sortedByDescending { it.length }

    /** First syllables of 하다 forms glued to a noun: 해/해줘/했다/하고/한/할/합니다/함. */
    private val KOREAN_HADA_STARTS = setOf('하', '해', '했', '한', '할', '합', '함', '됐', '돼', '되', '된', '될')

    private val HINDI_FUNCTION_WORDS = setOf(
        // pronouns and demonstratives
        // "mani" is not a spelling anyone chooses, but it is what the recogniser hands us
        // for मैं, so it belongs here with the word it means.
        "main", "mai", "mani", "mein", "mera", "meri", "mere", "hum", "hamara", "humara",
        "tum", "tera", "teri", "tere", "tu", "aap", "apna", "apne", "apni",
        "yeh", "ye", "yah", "voh", "vo", "vah", "woh", "iska", "uska", "inka", "unka",
        "isko", "usko", "inko", "unko", "ise", "use", "jo", "jis", "jise",
        // postpositions and the wala family
        "ka", "ki", "ke", "ko", "se", "par", "pe", "tak", "liye", "lie",
        "wala", "vala", "waala", "vaala", "wali", "vali", "wale", "vale",
        // auxiliaries and very common verbs
        "hai", "hain", "hu", "hun", "hoon", "ho", "hota", "hoti", "hote",
        "tha", "thi", "the", "hoga", "hogi", "honge", "raha", "rahi", "rahe",
        "kar", "karna", "karne", "karo", "kiya", "kiye", "karu", "karoon", "karunga",
        "ja", "jaa", "jaega", "jaunga", "jaoonga", "gaya", "gayi", "gaye",
        "de", "dena", "diya", "di", "le", "lena", "liya", "lo", "mil", "mila",
        // conjunctions and particles
        "aur", "ya", "lekin", "magar", "kyunki", "kyonki", "to", "toh", "phir",
        "bhi", "bas", "agar", "warna", "varna", "matlab", "jaise", "waise", "vaise",
        // negation and question words
        "nahi", "nahin", "na", "mat", "kya", "kyun", "kyon", "kaise", "kaisa", "kaisi",
        "kab", "kahan", "kaun", "kitna", "kitne", "kitni",
        // quantity and degree
        "kuch", "kuchh", "sab", "sabhi", "bahut", "thoda", "thodi", "zyada", "jyada",
        "sirf", "sirph", "bilkul", "itna", "itne", "utna",
        // time
        "kal", "aaj", "aj", "abhi", "ab", "parso", "subah", "shaam", "raat",
        // vocatives and discourse words -- the ones actually observed being eaten
        "bhai", "yaar", "acha", "achha", "achchha", "accha", "thik", "theek", "sahi",
        "haan", "han", "arre", "arey", "chalo", "dekh", "dekho", "bol", "bolo", "batao",
    )
}
