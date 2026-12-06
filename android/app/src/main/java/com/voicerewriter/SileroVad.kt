package com.voicerewriter

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * Silero VAD v5 over ONNX Runtime. Feed fixed [CHUNK]-sample 16 kHz frames and get
 * a speech probability (0..1). The model is stateful (LSTM + context), so call
 * [reset] at the start of each utterance. Best-effort: [create] returns null
 * if the model/runtime is unavailable, and callers simply skip VAD.
 *
 * **The graph wants [CONTEXT] + [CHUNK] samples, not [CHUNK].** Silero v5 keeps a 64-sample
 * overlap between windows, and the exported ONNX does *not* maintain it — the reference Python
 * wrapper concatenates the previous window's tail onto the current one before every call. Feed
 * a bare 512 and the input dimension is dynamic, so nothing errors: the model simply returns
 * ~0.001 for every frame, including obvious speech, and any auto-stop built on it can never
 * fire at any threshold. Verified against this exact asset off-device: clear speech scores
 * max 0.032 without the context and 1.000 with it.
 */
class SileroVad private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val srTensor: OnnxTensor,
) {
    companion object {
        const val CHUNK = 512 // samples per frame at 16 kHz (~32 ms)

        /** Overlap the graph expects in front of each window. Silero v5: 64 at 16 kHz. */
        private const val CONTEXT = 64
        private const val SAMPLE_RATE = 16_000L
        private val INPUT_SHAPE = longArrayOf(1L, (CONTEXT + CHUNK).toLong())
        private val STATE_SHAPE = longArrayOf(2L, 1L, 128L)

        @Volatile private var shared: SileroVad? = null
        private val activeSharedUsers = AtomicInteger(0)

        /** Stray frames over the threshold happen, scattered through noise; a word is this many in a row (~0.1s). */
        private const val MIN_SPEECH_FRAMES = 3
        /** A frame at or above this is speech (the recorder's auto-stop uses it too). */
        const val SPEECH_PROB = 0.5f

        internal fun enoughSpeech(probs: List<Float>): Boolean {
            var run = 0
            for (p in probs) {
                run = if (p >= SPEECH_PROB) run + 1 else 0
                if (run >= MIN_SPEECH_FRAMES) return true
            }
            return false
        }

        /** Process-wide cached instance (the model loads once); null if unavailable. */
        fun shared(context: Context): SileroVad? {
            shared?.takeUnless { it.isClosed }?.let { return it }
            synchronized(this) {
                shared?.takeUnless { it.isClosed }?.let { return it }
                shared = create(context)
                return shared
            }
        }

        /** 녹음 중 [trimMemory]로 해제되지 않도록 참조 카운트를 올려 공용 인스턴스를 획득한다. */
        internal fun retainShared(context: Context): SileroVad? = synchronized(this) {
            val inst = shared?.takeUnless { it.isClosed } ?: create(context)?.also { shared = it }
            if (inst != null) activeSharedUsers.incrementAndGet()
            inst
        }

        /** [retainShared]로 잡은 공용 인스턴스 참조를 반납한다. */
        internal fun releaseShared() {
            activeSharedUsers.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
        }

        /** 메모리 압박 시 녹음에 사용 중이 아닌 공용 Silero VAD 인스턴스를 안전하게 닫고 해제한다. */
        fun trimMemory() {
            val toClose = synchronized(this) {
                if (activeSharedUsers.get() > 0) return
                val cur = shared
                shared = null
                cur
            }
            toClose?.close()
        }

        /** A separate instance, for callers that can run while [shared] is mid-recording (the model is stateful). */
        fun create(context: Context): SileroVad? = try {
            val bytes = context.assets.open("silero_vad.onnx").use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val session = OrtSession.SessionOptions().use { opts ->
                // 32ms 프레임 추론에서 과다 스레드풀·비지-스핀을 막기 위해 단일 스레드·무스핀으로 고정한다.
                opts.setIntraOpNumThreads(1)
                opts.setInterOpNumThreads(1)
                opts.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(bytes, opts)
            }
            val srTensor = try {
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE)), longArrayOf())
            } catch (t: Throwable) {
                try { session.close() } catch (_: Exception) {}
                throw t
            }
            Log.i("SileroVad", "loaded; inputs=${session.inputNames} outputs=${session.outputNames}")
            SileroVad(env, session, srTensor)
        } catch (e: Exception) {
            Log.e("SileroVad", "failed to load Silero VAD", e)
            null
        }
    }

    private val inferLock = Any()
    @Volatile private var closed = false
    internal val isClosed: Boolean get() = closed

    private val state = FloatArray(2 * 128)

    /** Tail of the previous window, prepended to the next one. Zeroed for the first frame. */
    private val context = FloatArray(CONTEXT)

    /** Scratch for the concatenated [CONTEXT] + [CHUNK] input, reused across frames. */
    private val inputBuf = FloatArray(CONTEXT + CHUNK)

    /** [hasSpeech]에서 청크 복사 시 재사용하는 스크래치 버퍼. */
    private val chunkScratch = FloatArray(CHUNK)

    fun reset() {
        synchronized(inferLock) {
            resetLocked()
        }
    }

    private fun resetLocked() {
        state.fill(0f)
        context.fill(0f)
    }

    /** Speech probability for [chunk] (exactly [CHUNK] samples, normalized -1..1). */
    fun process(chunk: FloatArray): Float = synchronized(inferLock) {
        if (closed) return@synchronized 0f
        processLocked(chunk)
    }

    private fun processLocked(chunk: FloatArray): Float {
        context.copyInto(inputBuf, 0)
        chunk.copyInto(inputBuf, CONTEXT, 0, CHUNK)
        val input = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputBuf), INPUT_SHAPE)
        val st = OnnxTensor.createTensor(env, FloatBuffer.wrap(state), STATE_SHAPE)
        try {
            session.run(mapOf("input" to input, "state" to st, "sr" to srTensor)).use { out ->
                val prob = readProb(out[0])
                readState(out[1], state)
                // 이전 윈도우 끝부분을 다음 호출의 컨텍스트로 이어붙인다.
                chunk.copyInto(context, 0, CHUNK - CONTEXT, CHUNK)
                return prob
            }
        } finally {
            input.close()
            st.close()
        }
    }

    /** 다차원 Java 배열 박싱/할당 없이 출력 텐서 [FloatBuffer]에서 직접 확률을 읽는다. */
    private fun readProb(outVal: OnnxValue): Float {
        if (outVal is OnnxTensor) {
            val fb = outVal.floatBuffer
            if (fb != null && fb.remaining() >= 1) return fb.get()
        }
        val v = outVal.value
        if (v is Array<*> && v.isNotEmpty()) {
            val row = v[0]
            if (row is FloatArray && row.isNotEmpty()) return row[0]
        }
        return 0f
    }

    /** 출력 상태 텐서 `[2, 1, 128]`을 [FloatBuffer]에서 바로 [dst]로 복사한다. */
    private fun readState(outVal: OnnxValue, dst: FloatArray) {
        if (outVal is OnnxTensor) {
            val fb = outVal.floatBuffer
            if (fb != null && fb.remaining() >= dst.size) {
                fb.get(dst)
                return
            }
        }
        @Suppress("UNCHECKED_CAST")
        val ns = outVal.value as? Array<Array<FloatArray>> ?: return
        var k = 0
        for (a in 0 until minOf(2, ns.size)) {
            val inner = ns[a]
            if (inner.isEmpty()) continue
            val row = inner[0]
            val n = minOf(128, row.size, dst.size - k)
            for (c in 0 until n) dst[k++] = row[c]
        }
    }

    /** Whether [samples] (normalized -1..1) contain speech, judged from a fresh state. */
    fun hasSpeech(samples: FloatArray): Boolean = synchronized(inferLock) {
        if (closed) return@synchronized false
        resetLocked()
        val count = samples.size / CHUNK
        var run = 0
        for (i in 0 until count) {
            samples.copyInto(chunkScratch, 0, i * CHUNK, (i + 1) * CHUNK)
            val p = processLocked(chunkScratch)
            run = if (p >= SPEECH_PROB) run + 1 else 0
            if (run >= MIN_SPEECH_FRAMES) return@synchronized true
        }
        false
    }

    fun close() {
        synchronized(inferLock) {
            if (closed) return
            closed = true
            try { srTensor.close() } catch (_: Exception) {}
            try { session.close() } catch (_: Exception) {}
        }
    }
}
