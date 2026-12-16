package com.voicerewriter

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.voicerewriter.textproc.HallucinationFilter
import com.voicerewriter.textproc.RepetitionLoop
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 공식 Cohere Transcribe 2.0 Nano (`CohereLabs/cohere-transcribe-2.0-nano`)를
 * Qualcomm QNN HTP (`libcohere_qnn.so` + `qnn-runtime:2.40.0`)에서 직접 실행하는 온디바이스 STT 런타임.
 *
 * `encoder.bin` (고정 20초, `ENC_MEL_FRAMES = 2000`, `ENC_OUT_FRAMES = 250`)과
 * `decoder.bin` (고정 1토큰 스텝, `DEC_MAX_SEQ = 256`)을 [NpuLoadGuard] 보호 아래 로드하며,
 * 20초를 넘는 녹음은 조용한 지점에서 분할해 전사한다.
 */
object CohereQnn {
    private const val TAG = "CohereQnn"

    const val ENC_MEL_FRAMES = 2000
    const val DEC_MAX_SEQ = 256
    internal const val WINDOW_S = 19.0
    private const val MIN_WINDOW_S = 12.0
    private const val LOOP_SPLIT_MIN_S = 2.0
    private const val TOKENS_PER_S = 12
    private const val MIN_TOKEN_BUDGET = 32

    @Volatile private var libLoaded = false
    @Volatile private var adspPathSet = false

    private val lock = Mutex()
    @Volatile private var nativeHandle: Long = 0L
    @Volatile private var tokenizer: CohereTokenizer? = null
    @Volatile private var loadedModelId: String? = null
    @Volatile private var lastUsedAtMs: Long = 0L
    internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000L }

    val isLoaded: Boolean get() = nativeHandle != 0L

    private fun ensureLibraryLoaded(nativeLibDir: String? = null): Boolean {
        if (libLoaded) return true
        synchronized(this) {
            if (libLoaded) return true
            try {
                System.loadLibrary("cohere_qnn")
                libLoaded = true
                return true
            } catch (t: Throwable) {
                if (!nativeLibDir.isNullOrBlank()) {
                    val direct = File(nativeLibDir, "libcohere_qnn.so")
                    if (direct.isFile) {
                        try {
                            System.load(direct.absolutePath)
                            libLoaded = true
                            return true
                        } catch (t2: Throwable) {
                            Log.w(TAG, "libcohere_qnn direct load failed: ${t2.message}")
                        }
                    }
                }
                Log.w(TAG, "libcohere_qnn unavailable: ${t.message}")
                return false
            }
        }
    }

    /** 유효 Mel 프레임 수에 비례한 최대 생성 토큰 예산을 계산한다(초당 12토큰, 최소 32, 캐시 상한 내 클램프). */
    internal fun maxNewTokensFor(validMelFrames: Int, promptLen: Int): Int {
        val byDuration = (validMelFrames / 100.0 * TOKENS_PER_S).toInt()
        val cap = (DEC_MAX_SEQ - promptLen).coerceAtLeast(1)
        return byDuration.coerceAtLeast(MIN_TOKEN_BUDGET).coerceAtMost(cap)
    }

    private fun ensureLoaded(context: Context, modelId: String): Pair<Long, CohereTokenizer> {
        val cur = nativeHandle
        val curTok = tokenizer
        if (cur != 0L && curTok != null && loadedModelId == modelId) return cur to curTok

        releaseLocked()

        val m = WhisperModelManager.model(modelId)
        val dir = WhisperModelManager.modelFile(context, modelId)
        check(LocalSherpaStt.isReady(dir, m)) { "${m.label} isn't downloaded yet." }

        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        check(ensureLibraryLoaded(nativeLibDir)) { "Cohere NPU native library (libcohere_qnn.so) is not available." }

        val guard = NpuLoadGuard(dir, AppUpdater.installedVersionCode(context))
        guard.begin()

        if (!adspPathSet) {
            synchronized(OnDeviceStt.adspEnvLock) {
                if (!adspPathSet) {
                    runCatching { OfflineRecognizer.prependAdspLibraryPath(nativeLibDir) }
                    runCatching { nativePrependAdspPath(nativeLibDir) }
                    adspPathSet = true
                }
            }
        }

        val t0 = System.currentTimeMillis()
        val encFile = File(dir, "encoder.bin")
        val decFile = File(dir, "decoder.bin")
        val tokFile = File(dir, "tokens.txt")
        return try {
            val tok = CohereTokenizer.load(tokFile)
            val hdl = nativeOpen(encFile.absolutePath, decFile.absolutePath)
            check(hdl != 0L) { "Failed to load Cohere QNN context binaries." }
            nativeHandle = hdl
            tokenizer = tok
            loadedModelId = modelId
            Log.i(TAG, "loaded $modelId on QNN HTP in ${System.currentTimeMillis() - t0}ms")
            hdl to tok
        } finally {
            guard.end()
        }
    }

    suspend fun transcribe(
        context: Context,
        settings: Settings,
        samples: FloatArray,
    ): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val t0 = System.nanoTime()
            val (hdl, tok) = ensureLoaded(context, settings.sttModel)
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            val language = DictationLanguage.normalize(settings.sttLanguage)
            val promptIds = tok.buildPrompt(language, clean = true)
            val parts = LocalSherpaStt.windows(
                samples,
                maxWindowSec = WINDOW_S,
                minWindowSec = MIN_WINDOW_S,
            )
            val partLog = ArrayList<String>(parts.size)

            fun decode(part: FloatArray): String {
                val feat = CohereMelFbank.compute(part, fixedFrames = ENC_MEL_FRAMES, channelFirst = true)
                if (feat.validFrames <= 0 || !feat.hasSignal) {
                    partLog += "silence"
                    return ""
                }
                val budget = maxNewTokensFor(feat.validFrames, promptIds.size)
                val d0 = System.nanoTime()
                val tokenIds = nativeTranscribeWindow(
                    hdl,
                    feat.mel,
                    feat.validFrames,
                    promptIds,
                    tok.eosId,
                    budget,
                    settings.npuDiagnostics,
                ) ?: error("Cohere QNN execution failed.")
                partLog += "${(System.nanoTime() - d0) / 1_000_000}ms/${tokenIds.size}tok"
                return tok.decode(tokenIds)
            }

            val text = parts.mapNotNull { r ->
                val part = if (r.first == 0 && r.last == samples.size - 1) samples
                else samples.copyOfRange(r.first, r.last + 1)
                var out = decode(part)
                if (RepetitionLoop.start(out) >= 0) {
                    Log.w(TAG, "window of ${part.size / 16_000.0}s ended in a repetition loop (${out.length} chars), decoding in halves")
                    partLog += "loop"
                    val again = if (part.size >= LOOP_SPLIT_MIN_S * 16_000) {
                        val cut = LocalSherpaStt.quietest(part, part.size * 3 / 10, part.size * 7 / 10)
                        listOf(part.copyOfRange(0, cut), part.copyOfRange(cut, part.size))
                            .map { RepetitionLoop.cut(decode(it)) }
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                    } else ""
                    out = again.ifEmpty { RepetitionLoop.cut(out) }
                }
                out.ifEmpty { null }
            }.joinToString(" ")

            val cleaned = HallucinationFilter.clean(text)
            if (cleaned.length != text.length) {
                partLog += "hallucination ${text.length}->${cleaned.length}"
            }
            lastUsedAtMs = clockMs()
            Log.i(TAG, "${settings.sttModel}: ${samples.size / 16_000.0}s, load ${loadMs}ms, decode $partLog -> ${cleaned.length} chars")
            cleaned
        }
    }

    suspend fun warm(context: Context, settings: Settings) = withContext(Dispatchers.Default) {
        runCatching {
            lock.withLock {
                ensureLoaded(context, settings.sttModel)
                lastUsedAtMs = clockMs()
            }
        }.onFailure { Log.w(TAG, "warm failed", it) }
    }

    suspend fun release() = withContext(NonCancellable + Dispatchers.Default) {
        lock.withLock { releaseLocked() }
    }

    suspend fun releaseIfIdle(minIdleMs: Long = 0L): Boolean = withContext(NonCancellable + Dispatchers.Default) {
        if (nativeHandle == 0L) return@withContext false
        if (!lock.tryLock()) return@withContext false
        try {
            if (nativeHandle == 0L) return@withContext false
            if (minIdleMs > 0L && lastUsedAtMs > 0L && clockMs() - lastUsedAtMs < minIdleMs) {
                return@withContext false
            }
            releaseLocked()
            true
        } finally {
            lock.unlock()
        }
    }

    private fun releaseLocked() {
        val hdl = nativeHandle
        nativeHandle = 0L
        tokenizer = null
        loadedModelId = null
        lastUsedAtMs = 0L
        if (hdl != 0L) {
            runCatching { nativeClose(hdl) }
            Log.i(TAG, "released cached Cohere QNN session")
        }
    }

    @JvmStatic private external fun nativePrependAdspPath(nativeLibDir: String)
    @JvmStatic private external fun nativeOpen(encBinPath: String, decBinPath: String): Long
    @JvmStatic private external fun nativeTranscribeWindow(
        handle: Long,
        mel: FloatArray,
        validMelFrames: Int,
        promptIds: IntArray,
        eosId: Int,
        maxNewTokens: Int,
        diagnostics: Boolean,
    ): IntArray?
    @JvmStatic private external fun nativeClose(handle: Long)
}
