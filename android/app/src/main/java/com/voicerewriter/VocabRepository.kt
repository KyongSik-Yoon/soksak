package com.voicerewriter

import android.content.Context
import android.util.Log
import com.voicerewriter.textproc.VocabCorrector
import com.voicerewriter.textproc.VocabEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Stores the personal vocabulary as JSON in filesDir/vocab.json. On-device only —
 * never uploaded. Small list, so we read/write the whole file each time.
 */
class VocabRepository internal constructor(private val file: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, "vocab.json"))

    companion object {
        /** vocab.json 동시 읽기/쓰기 충돌을 막는 프로세스 전역 락. */
        private val fileLock = Any()

        /** 파일 경로별 인메모리 캐시(lastModified + length 검증으로 외부/테스트 변경 자동 무효화). */
        private data class CachedVocab(
            val lastModified: Long,
            val length: Long,
            val entries: List<VocabEntry>,
        )

        private const val MAX_CACHE_FILES = 8
        private val cache = object : LinkedHashMap<String, CachedVocab>(MAX_CACHE_FILES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedVocab>?): Boolean =
                size > MAX_CACHE_FILES
        }

        private fun cacheKey(f: File): String = runCatching { f.canonicalPath }.getOrElse { f.absolutePath }

        private const val MAX_DIFF_TOKENS = 400
        private const val MAX_HUNK_BEFORE = 4
        private const val MAX_HUNK_AFTER = 3
        private const val MAX_EDITS_PER_LEARN = 5

        private val DIFF_TOKEN_RE = Regex("[\\p{L}\\p{N}'’.@/_+#:-]+")

        /** 양쪽 끝에 동일하게 붙은 한국어 조사 접미사(긴 조사 우선 매칭). */
        private val KOREAN_PARTICLE_SUFFIXES = listOf(
            "에서", "에게", "으로", "까지", "부터", "처럼", "보다", "이랑",
            "은", "는", "이", "가", "을", "를", "의", "에", "로", "과", "와", "도", "만", "랑",
        )

        /**
         * 편집 전후 문장에서 단어 단위 LCS diff로 치환 구간을 추출하고,
         * 양쪽 끝에 동일하게 붙은 한국어 조사를 제거해 학습할 `(wrong, right)` 목록을 반환한다.
         */
        internal fun extractCorrections(original: String, edited: String): List<Pair<String, String>> {
            val a = tokenizeForDiff(original)
            val b = tokenizeForDiff(edited)
            if (a.isEmpty() || b.isEmpty()) return emptyList()
            if (a.size > MAX_DIFF_TOKENS || b.size > MAX_DIFF_TOKENS) return emptyList()

            val m = a.size
            val n = b.size
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in m - 1 downTo 0) {
                for (j in n - 1 downTo 0) {
                    dp[i][j] = if (a[i].equals(b[j], ignoreCase = true)) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }

            val anchors = ArrayList<Pair<Int, Int>>()
            var i = 0
            var j = 0
            while (i < m && j < n) {
                when {
                    a[i].equals(b[j], ignoreCase = true) -> {
                        anchors.add(i to j)
                        i++; j++
                    }
                    dp[i + 1][j] >= dp[i][j + 1] -> i++
                    else -> j++
                }
            }
            anchors.add(m to n)

            val subs = ArrayList<Pair<String, String>>()
            var prevA = 0
            var prevB = 0
            var changedHunks = 0
            for ((ai, bj) in anchors) {
                val beforeSlice = a.subList(prevA, ai)
                val afterSlice = b.subList(prevB, bj)
                prevA = ai + 1
                prevB = bj + 1
                if (beforeSlice.isEmpty() && afterSlice.isEmpty()) continue
                changedHunks++
                if (beforeSlice.isEmpty() || afterSlice.isEmpty()) continue
                // 안전 상한: diff 구간이 과도하게 길면 문장 재작성으로 간주하고 학습하지 않는다.
                if (beforeSlice.size > MAX_HUNK_BEFORE || afterSlice.size > MAX_HUNK_AFTER) continue
                if (beforeSlice.size >= 3 && afterSlice.size >= 3) continue
                val (wrong, right) = stripSharedKoreanParticle(
                    beforeSlice.joinToString(" "),
                    afterSlice.joinToString(" "),
                )
                if (wrong.equals(right, ignoreCase = true)) continue
                if (isLearnableTerm(wrong) && isLearnableTerm(right)) {
                    subs.add(wrong to right)
                }
            }
            if (changedHunks > MAX_EDITS_PER_LEARN || subs.isEmpty() || subs.size > MAX_EDITS_PER_LEARN) {
                return emptyList()
            }
            return subs
        }

        private fun tokenizeForDiff(text: String): List<String> =
            DIFF_TOKEN_RE.findAll(text)
                .map { it.value.trim('.', '\'', '’', '-', '/', ':') }
                .filter { it.isNotEmpty() }
                .toList()

        internal fun stripSharedKoreanParticle(wrong: String, right: String): Pair<String, String> {
            for (p in KOREAN_PARTICLE_SUFFIXES) {
                if (wrong.endsWith(p) && right.endsWith(p)) {
                    val wStem = wrong.substring(0, wrong.length - p.length).trim()
                    val rStem = right.substring(0, right.length - p.length).trim()
                    if (wStem.length >= 2 && rStem.length >= 2) {
                        return wStem to rStem
                    }
                }
            }
            return wrong to right
        }

        private fun isLearnableTerm(s: String): Boolean {
            if (s.length < 2 || s.length > 40) return false
            if ('@' in s) return false
            val lower = s.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("www.")) return false
            if (s.none { it.isLetter() }) return false
            return s.all { it.isLetterOrDigit() || it in " .'’-_/+:#" }
        }
    }

    /** 임시 파일에 쓴 뒤 renameTo로 원자적 교체한다. */
    private fun writeAtomically(content: String) = synchronized(fileLock) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(content)
            if (!tmp.renameTo(file)) {
                file.writeText(content)
                tmp.delete()
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    suspend fun get(): List<VocabEntry> = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            val key = cacheKey(file)
            if (!file.exists()) {
                cache.remove(key)
                return@synchronized emptyList()
            }
            val lm = file.lastModified()
            val len = file.length()
            cache[key]?.let { hit ->
                if (hit.lastModified == lm && hit.length == len) return@synchronized hit.entries
            }
            try {
                val arr = JSONArray(file.readText())
                val parsed = (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val canonical = o.optString("canonical").trim()
                    if (canonical.isEmpty()) return@mapNotNull null
                    val aliasArr = o.optJSONArray("aliases")
                    val aliases = if (aliasArr != null)
                        (0 until aliasArr.length()).map { aliasArr.optString(it).trim() }.filter { it.isNotEmpty() }
                    else emptyList()
                    val expansion = o.optString("expansion").trim().ifEmpty { null }
                    val source = o.optString("source").trim().ifEmpty { "manual" }
                    val learnedArr = o.optJSONArray("learnedAliases")
                    val learned = if (learnedArr != null)
                        (0 until learnedArr.length()).map { learnedArr.optString(it).trim() }.filter { it.isNotEmpty() }
                    else emptyList()
                    VocabEntry(canonical, aliases, expansion, source, learned)
                }
                cache[key] = CachedVocab(lm, len, parsed)
                parsed
            } catch (e: Exception) {
                Log.e("VocabRepository", "failed to read $file", e); emptyList()
            }
        }
    }

    /** Add [wrong] as an alias of [right], merging into an existing canonical entry. */
    suspend fun learnAlias(wrong: String, right: String, source: String = "learned") {
        learnAliases(listOf(wrong to right), source = source)
    }

    /** 여러 오인식 교정 쌍을 한 번에 병합해 1회 디스크 저장으로 반영한다. */
    suspend fun learnAliases(pairs: List<Pair<String, String>>, source: String = "learned"): Int {
        if (pairs.isEmpty()) return 0
        val list = get().toMutableList()
        var added = 0
        for ((wrong, right) in pairs) {
            val w = wrong.trim(); val r = right.trim()
            if (w.isEmpty() || r.isEmpty() || w.equals(r, ignoreCase = true)) continue
            val idx = list.indexOfFirst { it.canonical.equals(r, ignoreCase = true) && !it.isSnippet }
            if (idx >= 0) {
                val e = list[idx]
                if (e.aliases.any { it.equals(w, ignoreCase = true) }) continue
                list[idx] = e.copy(
                    aliases = e.aliases + w,
                    learnedAliases = if (source == "learned") e.learnedAliases + w else e.learnedAliases,
                )
                added++
            } else {
                list.add(0, VocabEntry(
                    r, listOf(w), source = source,
                    learnedAliases = if (source == "learned") listOf(w) else emptyList(),
                ))
                added++
            }
        }
        if (added > 0) save(list)
        return added
    }

    /**
     * 인라인 편집 전후 텍스트의 단어 단위 diff로 오인식 교정 쌍을 자동 학습한다.
     * 다단어 치환("깃 랩" → "GitLab", "위스퍼 씨피피" → "whisper.cpp")과 양쪽 공통 한국어 조사 제거를 지원한다.
     * 학습된 `(wrong, right)` 목록을 반환한다.
     */
    suspend fun learnFromEditDetailed(original: String, edited: String): List<Pair<String, String>> {
        val subs = extractCorrections(original, edited)
        if (subs.isEmpty()) return emptyList()
        learnAliases(subs)
        return subs
    }

    /**
     * [learnFromEditDetailed]의 기존 호출부 하위 호환 래퍼. 학습된 항목 개수를 반환한다.
     */
    suspend fun learnFromEdit(original: String, edited: String): Int =
        learnFromEditDetailed(original, edited).size

    /** [packageName] 앱 컨텍스트에 맞춰 320자 예산 내 바이어스 프롬프트를 생성한다. */
    suspend fun biasPromptForPackage(packageName: String?, maxChars: Int = 320): String =
        VocabCorrector.biasPrompt(get(), maxChars = maxChars, packageName = packageName)

    /** The stored file as is, for [Backup]; null when there is no dictionary yet. */
    suspend fun rawJson(): String? = withContext(Dispatchers.IO) {
        synchronized(fileLock) { file.takeIf { it.exists() }?.readText() }
    }

    /** Replaces the dictionary with a [Backup]'s array (same format as this file). */
    suspend fun replaceJson(json: String): Unit = withContext(Dispatchers.IO) {
        JSONArray(json) // reject anything that isn't an array before overwriting
        synchronized(fileLock) {
            writeAtomically(json)
            cache.remove(cacheKey(file))
        }
    }

    /** 개인 단어장 파일을 삭제한다. */
    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            runCatching { file.delete() }
            runCatching { File(file.parentFile, "${file.name}.tmp").delete() }
            cache.remove(cacheKey(file))
        }
    }

    suspend fun save(entries: List<VocabEntry>) = withContext(Dispatchers.IO) {
        val arr = JSONArray()
        val normalized = ArrayList<VocabEntry>(entries.size)
        for (e in entries) {
            val canonical = e.canonical.trim()
            if (canonical.isEmpty()) continue
            val aliases = e.aliases.map { it.trim() }.filter { it.isNotEmpty() }
            val expansion = e.expansion?.trim()?.ifEmpty { null }
            val source = e.source.trim().ifEmpty { "manual" }
            val learned = e.learnedAliases.map { it.trim() }.filter { it.isNotEmpty() }
            normalized.add(VocabEntry(canonical, aliases, expansion, source, learned))
            arr.put(JSONObject()
                .put("canonical", canonical)
                .put("aliases", JSONArray(aliases))
                .apply { if (expansion != null) put("expansion", expansion) }
                .put("source", source)
                .apply {
                    if (learned.isNotEmpty()) put("learnedAliases", JSONArray(learned))
                })
        }
        synchronized(fileLock) {
            writeAtomically(arr.toString())
            // write-through 캐시 갱신으로 직후 get() 호출의 디스크 재파싱을 생략한다.
            cache[cacheKey(file)] = CachedVocab(file.lastModified(), file.length(), normalized)
        }
    }
}
