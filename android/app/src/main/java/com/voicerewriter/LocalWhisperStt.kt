package com.voicerewriter

import android.content.Context
import android.util.Log
import com.voicerewriter.textproc.HallucinationFilter
import com.whispercpp.whisper.WhisperContext
import com.whispercpp.whisper.WhisperCpuConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * On-device speech-to-text via whisper.cpp (vendored `:lib`). Lazily loads the
 * downloaded model into a cached WhisperContext (reused across dictations) and
 * transcribes 16 kHz mono float samples fully offline.
 *
 */
object LocalWhisperStt {

    private val loadLock = Mutex()
    @Volatile private var ctx: WhisperContext? = null
    @Volatile private var loadedId: String? = null
    @Volatile private var lastUsedAtMs: Long = 0L
    internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000L }

    val isLoaded: Boolean get() = ctx != null

    /**
     * Transcribe [samples] (16 kHz mono, normalized -1..1). Suspends on heavy CPU work.
     * [biasPrompt] (optional) primes the recognizer toward the user's vocabulary.
     */
    suspend fun transcribe(
        context: Context,
        settings: Settings,
        samples: FloatArray,
        biasPrompt: String? = null,
        previousText: String? = null,
    ): String {
        val id = settings.sttModel.ifBlank { WhisperModelManager.DEFAULT_MODEL }
        if (!WhisperModelManager.isReady(context, id)) {
            throw IllegalStateException("On-device model not downloaded. Open Settings → Models & language.")
        }
        val seconds = samples.size / AudioRecorder.SAMPLE_RATE.toFloat()
        val lang = DictationLanguage.normalize(settings.sttLanguage)
        val localizedBias = biasPrompt?.ifBlank { null }?.let { localizeGlossary(it, lang) }
        val prompt = buildPrompt(
            localizedBias,
            settings.promptExample,
            previousText,
        )
        // Non-English dictation is code-switched speech in practice: Korean full of English
        // tech terms ("worktree 만들고 MR 올려") decoded with a Korean language token, where
        // greedy decoding at each ambiguous step drifts into English. Beam search (5) and
        // natural segmentation hold it to the spoken language; the cost lands on decode
        // (~+344ms on a 9s clip, measured). English keeps greedy + single-segment.
        val codeSwitched = !DictationLanguage.isEnglish(lang)
        val beamSize = if (codeSwitched) 5 else 1
        val audioCtxFloor = if (WhisperModelManager.model(id).acft) 128 else 768

        // 모델 로드와 전사 전체를 loadLock으로 직렬화해 release()/모델 전환과 동시 실행되는 UAF를 방지한다.
        val raw = loadLock.withLock {
            val t0 = System.nanoTime()
            if (ctx == null || loadedId != id) {
                val old = ctx
                ctx = null
                loadedId = null
                old?.let { runCatching { it.release() } }
                ctx = withContext(Dispatchers.IO) {
                    WhisperContext.createContextFromFile(WhisperModelManager.modelFile(context, id).absolutePath)
                }
                loadedId = id
            }
            val whisper = ctx!!
            val tLoaded = System.nanoTime()
            try {
                // transcribeData runs on whisper's own single-thread dispatcher internally.
                whisper.transcribeData(
                    samples,
                    printTimestamp = false,
                    prompt = prompt,
                    language = lang,
                    beamSize = beamSize,
                    singleSegment = !codeSwitched,
                    // ACFT weights tolerate a context sized to the clip; 128 keeps a small margin.
                    audioCtxFloor = audioCtxFloor,
                ).also {
                    val tDone = System.nanoTime()
                    Log.i(
                        "LocalWhisperStt",
                        "model=$id audio=${"%.1f".format(seconds)}s " +
                            "load=${(tLoaded - t0) / 1_000_000}ms infer=${(tDone - tLoaded) / 1_000_000}ms " +
                            "threads=${WhisperCpuConfig.preferredThreadCount}",
                    )
                }
            } finally {
                lastUsedAtMs = clockMs()
            }
        }
        // Near-empty clips: Whisper echoes its prompt or previous streaming chunk, or recites a stock TV/YouTube line.
        val prevTail = previousText?.trim()?.takeLast(PREVIOUS_MAX).orEmpty()
        return HallucinationFilter.clean(
            cleanTranscript(raw),
            settings.promptExample,
            localizedBias,
            previousText = prevTail,
        )
    }

    /**
     * Preload the model context ahead of the first dictation (e.g. on service start) so
     * the first transcription doesn't pay the createContextFromFile cost. Best-effort:
     * returns quietly if the model isn't downloaded. Reuses the same cached ctx/loadedId
     * as [transcribe], so a warmed context is used directly by the next call.
     */
    suspend fun warm(context: Context, modelId: String) {
        val id = modelId.ifBlank { WhisperModelManager.DEFAULT_MODEL }
        if (!WhisperModelManager.isReady(context, id)) return
        loadLock.withLock {
            if (ctx != null && loadedId == id) {
                lastUsedAtMs = clockMs()
                return  // already warm
            }
            val t0 = System.nanoTime()
            val old = ctx
            ctx = null
            loadedId = null
            old?.let { runCatching { it.release() } }
            ctx = withContext(Dispatchers.IO) {
                WhisperContext.createContextFromFile(WhisperModelManager.modelFile(context, id).absolutePath)
            }
            loadedId = id
            lastUsedAtMs = clockMs()
            Log.i("LocalWhisperStt", "warm model=$id load=${(System.nanoTime() - t0) / 1_000_000}ms")
        }
    }

    /** 로드된 Whisper 컨텍스트를 락 보호 하에 해제한다. */
    suspend fun release() {
        loadLock.withLock {
            val old = ctx
            ctx = null
            loadedId = null
            lastUsedAtMs = 0L
            if (old != null) {
                withContext(Dispatchers.IO) { runCatching { old.release() } }
                Log.i("LocalWhisperStt", "released cached whisper context")
            }
        }
    }

    /**
     * 전사 중이 아니고 마지막 사용 후 [minIdleMs] 이상 지났을 때만 안전하게 해제한다.
     * 전사 중이라 락을 즉시 잡지 못하면 대기하지 않고 false를 반환한다.
     */
    suspend fun releaseIfIdle(minIdleMs: Long = 0L): Boolean {
        if (ctx == null) return false
        if (!loadLock.tryLock()) return false
        return try {
            val old = ctx ?: return false
            if (minIdleMs > 0L && lastUsedAtMs > 0L && clockMs() - lastUsedAtMs < minIdleMs) {
                return false
            }
            ctx = null
            loadedId = null
            lastUsedAtMs = 0L
            withContext(Dispatchers.IO) { runCatching { old.release() } }
            Log.i("LocalWhisperStt", "released idle whisper context")
            true
        } finally {
            loadLock.unlock()
        }
    }

    /**
     * Whisper reads initial_prompt as preceding transcript, so its language leans the decoder.
     * "Glossary: GitLab, MR, worktree." is an English sentence; in front of Korean speech it
     * pulls toward English. Keep the terms, swap the English frame for a Korean one.
     */
    internal fun localizeGlossary(prompt: String, lang: String): String = when (lang) {
        "ko" -> if (prompt.startsWith(GLOSSARY_PREFIX)) "용어: " + prompt.removePrefix(GLOSSARY_PREFIX) else prompt
        else -> prompt
    }

    private const val GLOSSARY_PREFIX = "Glossary: "

    /**
     * Glossary first, style example next: whisper.cpp keeps the *end* of an over-long prompt,
     * and the text right before the audio is what the decoder imitates most. When a dictation
     * is decoded in pieces ([StreamingWhisper]), what was said so far ([previous], its last
     * [PREVIOUS_MAX] chars) goes last: it is literally the text this audio continues.
     */
    internal fun buildPrompt(glossary: String?, example: String?, previous: String? = null): String? =
        listOfNotNull(
            glossary?.trim()?.ifBlank { null },
            example?.trim()?.ifBlank { null },
            previous?.trim()?.takeLast(PREVIOUS_MAX)?.ifBlank { null },
        )
            .joinToString(" ")
            .ifBlank { null }

    private const val PREVIOUS_MAX = 200

    /** Strip whisper's bracketed non-speech markers (e.g. [BLANK_AUDIO], [Music]). */
    private fun cleanTranscript(s: String): String =
        s.replace(Regex("\\[[^\\]]*]"), "").trim()
}
