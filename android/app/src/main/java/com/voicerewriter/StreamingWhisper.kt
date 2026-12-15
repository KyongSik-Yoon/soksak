package com.voicerewriter

import android.content.Context
import android.util.Log
import com.voicerewriter.textproc.HallucinationFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Decodes a Whisper dictation in pieces while the user is still talking, so that when they stop
 * only the last few seconds are left to transcribe.
 *
 * Whisper's encoder cost grows with the clip, so a 20s dictation used to mean ~20s of waiting
 * after the tap. Here the take is cut at pauses — the first pause of >= [PAUSE_S] once the
 * pending piece is >= [MIN_PIECE_S] long — and each piece is decoded as soon as it exists, with
 * the text so far as its prompt. Benchmarked on Korean (scripts/chunk_bench_*.py, 2026-11-08):
 * same accuracy on 15s code-switched dictation (22.6% vs 23.8% CER), much better on longer or
 * pause-y takes (whole-clip decoding dropped entire sentences past ~30s: 45% vs 14% CER on real
 * speech), and ~3s instead of ~20s of waiting after stop.
 *
 * The NPU path takes no prompt, so its pieces don't see the text before them.
 * Saved recordings (Retry, Compare) still decode whole.
 */
class StreamingWhisper(
    private val context: Context,
    private val settings: Settings,
    private val recorder: AudioRecorder,
    private val scope: CoroutineScope,
    private val bias: suspend () -> String?,
) {
    companion object {
        private const val TAG = "StreamingWhisper"
        const val PAUSE_S = 0.5

        /**
         * Quiet mode's pause. Longer, because its speech test ([QuietSpeechDetector]) misses the
         * weakest whispers, and a missed stretch must not pass for a pause and split a word.
         */
        const val QUIET_PAUSE_S = 0.7

        /**
         * Quiet mode takes a shorter pause the longer a piece has been waiting for one: 0.7s was
         * never found inside 28s of whispering read aloud (phone log, build-166), where spoken
         * takes cut every 5-9s. Past [RELAX_2_S] the piece is close to the NPU's 14s window,
         * which is cut at its quietest 0.2s whatever happens, so a 0.3s gap loses nothing.
         */
        const val RELAX_1_S = 8.0
        const val RELAX_1_PAUSE_S = 0.5
        const val RELAX_2_S = 11.0
        const val RELAX_2_PAUSE_S = 0.3

        /** Frames in a row before a sound counts as whispering (0.1s), as the auto-stop asks: a click or a breath is not a word and must not end a pause. */
        const val QUIET_SPEECH_RUN = 5
        const val MIN_PIECE_S = 5.0

        /** A spoken piece this long that loudness has not cut is cut at a Silero pause of [VAD_PAUSE_S]. */
        const val VAD_AFTER_S = RELAX_2_S
        const val VAD_PAUSE_S = RELAX_2_PAUSE_S

        /**
         * Speech Silero must have heard in a piece for it to be decoded. Shorter than
         * [MIN_VOICED_S]: a one-word answer is under 0.3s of its chunks, and this check only has
         * to stop pieces with no speech at all.
         */
        private const val MIN_VAD_VOICED_S = 0.1

        /**
         * See [vadTrusted]. Not measured, set between what the phone logs showed: takes Silero
         * did not hear (soft or whispered) had it at 0-10% of the voiced frames — one sat right
         * on a first value of 10% and was trusted — and takes it heard at 65% and more.
         */
        const val VAD_TRUST = 0.3
        private const val FRAME = 320 // 20ms
        private const val SR = AudioRecorder.SAMPLE_RATE
        /** A piece needs this much sound to be decoded; whisper invents text for silence. */
        private const val MIN_VOICED_S = 0.3

        const val TAIL_MARGIN_S = 0.4

        /**
         * 조용히 말하기에서 이미 앞 조각이 있는 긴 녹음의 마지막 꼬리 조각은 자동 중지 대기(2.2~5초)가
         * 통째로 붙어 전체 길이가 길어질 수 있다(2026-11-28 로그: 총 2.77s 중 실제 소리 0.1s에서 "감사합니다.").
         * 전체 길이 대신 [QuietSpeechDetector]가 말로 본 소리 길이 상한으로 무음·잡음 꼬리 환각을 거른다.
         */
        const val QUIET_TAIL_MAX_VOICED_S = 1.0

        private val QUIET_TAIL_HALLUCINATIONS = setOf("감사합니다", "감사합니다감사합니다", "고맙습니다")

        /**
         * 조용히 말하기에서 앞 조각이 이미 있는 녹음의 마지막 꼬리 조각이 짧은 잡음만으로
         * 단독 감사 상투구를 냈는지 판정한다. 단독 1조각 녹음이나 다른 말이 섞인 문장은 건드리지 않는다.
         */
        internal fun dropsQuietTailHallucination(text: String, voicedSamples: Int, isQuietTail: Boolean): Boolean {
            if (!isQuietTail || voicedSamples > (QUIET_TAIL_MAX_VOICED_S * SR).toInt()) return false
            val n = HallucinationFilter.norm(text)
            return n.isNotEmpty() && n in QUIET_TAIL_HALLUCINATIONS
        }

        /**
         * End sample for the last piece: [TAIL_MARGIN_S] after the last voiced frame at or after
         * [pieceStart], never past [rawEnd]. Voiced is the same test the pieces use (10% of the
         * speech level). With no voiced frame, [rawEnd] — the voiced-length check skips it then.
         */
        internal fun tailEnd(e: List<Float>, pieceStart: Int, rawEnd: Int, lvl: Float): Int {
            val thr = maxOf(lvl * 0.1f, 1e-4f)
            val first = pieceStart / FRAME
            var last = -1
            for (i in e.indices.reversed()) {
                if (i < first) break
                if (e[i] > thr) { last = i; break }
            }
            if (last < 0) return rawEnd
            return minOf(rawEnd, (last + 1) * FRAME + (TAIL_MARGIN_S * SR).toInt())
        }

        /** How many pauses of each length a quiet-mode take had, for tuning the cut rule from a phone log. */
        internal fun pauseStats(flags: List<Float>): String {
            val edges = listOf(0.2, 0.3, 0.5, 0.7, 1.0)
            val counts = IntArray(edges.size)
            var run = 0
            var speech = 0
            fun close() { val s = run * FRAME / SR.toDouble(); edges.forEachIndexed { k, e -> if (s >= e) counts[k]++ }; run = 0 }
            for (f in flags) if (f < 0.5f) run++ else { speech++; close() }
            close()
            val total = flags.size * FRAME / SR.toDouble()
            return "%.1fs, speech %d%%, pauses %s".format(total, if (flags.isEmpty()) 0 else speech * 100 / flags.size,
                edges.indices.joinToString(" ") { ">=${edges[it]}s:${counts[it]}" })
        }

        /**
         * Silero's per-chunk verdicts ([AudioRecorder.speechFlags], 512 samples each) as frame
         * values from [fromFrame] on: 1 for speech, 0 for none, by the chunk under the frame's
         * middle. Stops at the last frame the chunks cover.
         */
        internal fun framesFromFlags(flags: BooleanArray, fromFrame: Int): List<Float> {
            val n = flags.size * SileroVad.CHUNK / FRAME
            return (fromFrame until n).map { if (flags[(it * FRAME + FRAME / 2) / SileroVad.CHUNK]) 1f else 0f }
        }

        /** Speech level and how far under it the take's quieter frames sit, for the log: the loudness cut needs pauses 26 dB down. */
        internal fun levelStats(e: List<Float>): String {
            if (e.isEmpty()) return "no frames"
            val sorted = e.sorted()
            fun db(p: Double) = (20 * kotlin.math.log10(maxOf(sorted[((sorted.size - 1) * p).toInt()], 1e-5f).toDouble())).toInt()
            return "p95 ${db(0.95)}dB p50 ${db(0.5)}dB p25 ${db(0.25)}dB p10 ${db(0.1)}dB"
        }

        /** Where to cut, the first frame not yet examined, and whether the VAD rule found it. */
        internal class Cut(val sample: Int, val nextFrame: Int, val byVad: Boolean)

        /**
         * The cut rule for spoken takes. By loudness first ([findCut] over the frame energies
         * [e]): that is the rule the chunk benchmark measured, and in a quiet room it cuts every
         * 5-9s. Where the room never gets 26 dB under the voice (a moving car: 100s in one
         * piece), a piece that has reached [VAD_AFTER_S] is cut at a [VAD_PAUSE_S] pause in
         * Silero's verdicts [vad] instead. The earlier of the two wins.
         */
        internal fun pickCut(e: List<Float>, vad: List<Float>?, pieceStart: Int, fromE: Int, fromVad: Int, level: Float): Cut? {
            val loud = findCut(e, pieceStart, fromE, level)
            val v = vad?.let { findCut(it, pieceStart, fromVad, 1f, pauseS = VAD_PAUSE_S, minPieceS = VAD_AFTER_S) }
            return when {
                loud == null && v == null -> null
                v == null || (loud != null && loud.first <= v.first) -> Cut(loud!!.first, loud.second, false)
                else -> Cut(v.first, v.second, true)
            }
        }

        /**
         * Whether Silero's verdicts can end the take or drop a piece: only when it has heard at
         * least [VAD_TRUST] of what the loudness test calls voiced ([voicedFrames] against
         * [vadFrames], counted over the take so far). A soft voice it does not hear at all
         * otherwise costs the whole take: 23.4s that Whisper could have read came back empty
         * because Silero heard 0.03s of it (phone log, build-175).
         */
        internal fun vadTrusted(voicedFrames: Int, vadSpeechFrames: Int): Boolean =
            vadSpeechFrames > 0 && vadSpeechFrames >= voicedFrames * VAD_TRUST

        /**
         * Why the piece [from, to) is not worth decoding, or null if it is. [voiced] is its
         * samples over the loudness test. Loud is not speech — road noise passes that test — so
         * Silero ([flags], per 512-sample chunk) must have heard some too, if it is [trusted]
         * ([vadTrusted]): one that hears next to nothing leaves the old rule and loses no words.
         */
        internal fun skipReason(voiced: Int, flags: BooleanArray?, from: Int, to: Int, trusted: Boolean): String? {
            if (voiced < MIN_VOICED_S * SR) return "sound %.2fs".format(voiced / SR.toFloat())
            if (flags == null || !trusted) return null
            val a = from / SileroVad.CHUNK
            val b = minOf(flags.size, (to - 1) / SileroVad.CHUNK + 1)
            var count = 0
            for (i in a until b) {
                if (flags[i]) count++
            }
            return skipReasonForSpeechChunks(voiced, count, trusted)
        }

        /**
         * 전체 `BooleanArray` 복사 없이 사전 집계된 말소리 청크 수로 조각 스킵 여부를 판정한다.
         * Silero VAD가 신뢰 가능(`trusted`)하고 말소리 청크를 기준 이상 감지했다면, 문장 끝부분 성량 저하나
         * VoxLock 후반부 감쇠로 `p95 - 20dB` 음량 기준(`MIN_VOICED_S`)에 못 미친 꼬리 조각도 살린다.
         * 단, `voiced <= 0`인 완전 무음(0 마스킹 등) 조각은 여전히 건너뛴다.
         */
        internal fun skipReasonForSpeechChunks(voiced: Int, speechChunks: Int?, trusted: Boolean): String? {
            if (speechChunks != null && trusted) {
                val speech = speechChunks * SileroVad.CHUNK
                if (speech < MIN_VAD_VOICED_S * SR) return "no speech by the VAD (%.2fs)".format(speech / SR.toFloat())
                if (voiced <= 0) return "sound 0.00s"
                return null
            }
            if (voiced < MIN_VOICED_S * SR) return "sound %.2fs".format(voiced / SR.toFloat())
            return null
        }

        /**
         * 일반 발화의 마지막 꼬리 조각 끝점을 결정한다.
         * Silero VAD가 신뢰 가능(`trustVad`)하면 도로 소음에서는 무음 꼬리를 잘라내면서도,
         * 문장 끝 성량 저하·VoxLock 감쇠 구간이 음량 문턱(`p95 - 20dB`)에 조기 절단되지 않도록 VAD 끝점을 따른다.
         */
        internal fun spokenTailEnd(
            energies: List<Float>,
            vadFrames: List<Float>?,
            trustVad: Boolean,
            pieceStart: Int,
            rawEnd: Int,
            lvl: Float,
        ): Int = if (trustVad && vadFrames != null) {
            tailEnd(vadFrames, pieceStart, rawEnd, 1f)
        } else {
            tailEnd(energies, pieceStart, rawEnd, lvl)
        }

        /** RMS of [a][from, to), normalized to 0..1. */
        internal fun rms(a: ShortArray, from: Int = 0, to: Int = a.size): Float {
            if (to <= from) return 0f
            var sum = 0.0
            for (i in from until to) { val v = a[i] / 32768.0; sum += v * v }
            return sqrt(sum / (to - from)).toFloat()
        }

        /** 95th percentile of [e] — the speech level, robust to a few loud clicks. */
        internal fun level(e: List<Float>): Float {
            if (e.isEmpty()) return 0f
            val sorted = e.sorted()
            return sorted[((sorted.size - 1) * 0.95).toInt()]
        }

        /**
         * Pure cut finder, shared with tests: given frame energies and where the pending piece
         * starts (sample offset), the sample offset to cut at, or null. Quiet = 26dB under the
         * speech level heard so far.
         */
        internal fun findCut(e: List<Float>, pieceStart: Int, fromFrame: Int, level: Float, pauseS: Double = PAUSE_S, relax: Boolean = false, minPieceS: Double = MIN_PIECE_S): Pair<Int, Int>? {
            val thr = maxOf(level * 0.05f, 1e-4f)
            fun frames(s: Double) = (s * SR / FRAME).toInt()
            val full = frames(pauseS)
            var run = 0
            // A run already in progress at fromFrame is counted from its start.
            val from = minOf(fromFrame, e.size)
            var i = from
            while (i > 0 && e[i - 1] < thr) { i--; run++ }
            i = from
            while (i < e.size) {
                run = if (e[i] < thr) run + 1 else 0
                val len = (i - run + 1) * FRAME - pieceStart // the piece up to where this pause began
                val need = when {
                    !relax -> full
                    len >= RELAX_2_S * SR -> minOf(full, frames(RELAX_2_PAUSE_S))
                    len >= RELAX_1_S * SR -> minOf(full, frames(RELAX_1_PAUSE_S))
                    else -> full
                }
                if (run >= need && len >= (minPieceS * SR).toInt()) {
                    return (i - run / 2) * FRAME to i + 1
                }
                i++
            }
            return null
        }
    }

    /**
     * 250ms 스캔 틱마다 `energies.sorted()` O(N log N) 정렬과 `energies.count { it > thr }` O(N) 스캔을
     * 없애기 위한 로그 스케일 히스토그램(2048버킷, 약 0.05dB 해상도).
     * 버킷 내 min/max 보간으로 단일·군집 값에서는 정확히 일치하고 연속 분포에서도 p95를 정밀하게 근사한다.
     */
    internal class EnergyHistogram {
            companion object {
                private const val NUM_BUCKETS = 2048
                private const val MIN_POS = 1e-5f
                private val LOG_MIN = ln(MIN_POS.toDouble()).toFloat()
                private val INV_LOG_SPAN = (NUM_BUCKETS - 2).toFloat() / -LOG_MIN
            }

            private val counts = IntArray(NUM_BUCKETS)
            private val minVal = FloatArray(NUM_BUCKETS)
            private val maxVal = FloatArray(NUM_BUCKETS)
            private var totalCount = 0
            private var maxBucket = -1

            private fun bucketOf(v: Float): Int {
                if (v <= 0f) return 0
                if (v <= MIN_POS) return 1
                val idx = 2 + ((ln(v.toDouble()).toFloat() - LOG_MIN) * INV_LOG_SPAN).toInt()
                return idx.coerceIn(2, NUM_BUCKETS - 1)
            }

            fun add(v: Float) {
                val b = bucketOf(v)
                val prev = counts[b]
                if (prev == 0) {
                    minVal[b] = v
                    maxVal[b] = v
                } else {
                    if (v < minVal[b]) minVal[b] = v
                    if (v > maxVal[b]) maxVal[b] = v
                }
                counts[b] = prev + 1
                totalCount++
                if (b > maxBucket) maxBucket = b
            }

            fun clear() {
                if (maxBucket >= 0) {
                    counts.fill(0, 0, maxBucket + 1)
                }
                totalCount = 0
                maxBucket = -1
            }

            /** [level]과 동등한 95번째 백분위수를 O(1) 상수 상한(상위 버킷 역순 스캔)으로 계산한다. */
            fun percentile95(): Float {
                val n = totalCount
                if (n <= 0 || maxBucket < 0) return 0f
                val targetIdx = ((n - 1) * 0.95).toInt()
                val needFromTop = n - targetIdx
                var cumTop = 0
                var b = maxBucket
                while (b >= 0) {
                    val c = counts[b]
                    if (c > 0) {
                        val prevTop = cumTop
                        cumTop += c
                        if (cumTop >= needFromTop) {
                            val lo = minVal[b]
                            val hi = maxVal[b]
                            if (lo == hi || c <= 1) return lo
                            val posFromTop = needFromTop - prevTop // 1..c
                            val posFromBottom = c - posFromTop // 0..c-1
                            val ratio = posFromBottom.toFloat() / (c - 1)
                            return lo + (hi - lo) * ratio
                        }
                    }
                    b--
                }
                return 0f
            }

            /** [thr]보다 큰 프레임 수를 O(버킷 수) 상수 시간으로 계산한다. */
            fun countGreaterThan(thr: Float): Int {
                if (totalCount <= 0 || maxBucket < 0) return 0
                val bThr = bucketOf(thr)
                if (bThr > maxBucket) return 0
                var sum = 0
                for (b in (bThr + 1)..maxBucket) {
                    sum += counts[b]
                }
                val c = counts[bThr]
                if (c > 0) {
                    val lo = minVal[bThr]
                    val hi = maxVal[bThr]
                    when {
                        lo > thr -> sum += c
                        hi > thr && hi > lo -> {
                            val frac = ((hi - thr) / (hi - lo)).coerceIn(0f, 1f)
                            sum += (c * frac).toInt()
                        }
                    }
                }
                return sum
            }
        }

    /**
     * Quiet mode (whispering): frames are judged by [QuietSpeechDetector] and [energies] holds 1
     * for speech, 0 for none. By plain loudness a whispered take was never cut — the room's
     * rumble under 500 Hz is louder than the whisper, so a pause is nowhere near 26 dB down —
     * and the whole of it was decoded after the stop: 39.8s in one piece, 6.8s of waiting,
     * against 1.1s for a spoken take in ten pieces (phone log, 2026-11-22).
     */
    private val quiet = if (settings.quietMode) QuietSpeechDetector(Int.MAX_VALUE, Int.MAX_VALUE) else null
    private var quietRun = 0 // speech frames in a row, for [QUIET_SPEECH_RUN]

    /**
     * Silero's verdict per frame (1 speech, 0 none) for a spoken take, beside [energies]: the
     * second chance of [pickCut]. Null in quiet mode or without the VAD.
     */
    private val vadFrames: ArrayList<Float>? = if (quiet == null && recorder.hasSpeechFlags()) ArrayList() else null
    private var vadSpeechCount = 0
    private var vadScanFrom = 0
    private var loudCuts = 0
    private var vadCuts = 0
    private val energies = ArrayList<Float>()  // touched only by scan()
    private val energyHist = EnergyHistogram() // touched only by scan()
    private var lastEnergyCount = 0
    private var lastVadCount = 0
    @Volatile private var currentLevel = 0f   // speech level for decode(), set by scan()
    @Volatile private var trustVad = false     // [vadTrusted] for the take so far, set by scan()
    private data class Piece(val range: IntRange, val isQuietTail: Boolean = false, val quietVoicedSamples: Int = 0, val gen: Int = 0)

    /**
     * 세대([AudioRecorder.streamGeneration])별 누적 전사 텍스트와 실패 상태를 원자적으로 관리한다.
     * 원음 전환으로 세대가 올라가면 구 세대의 텍스트·실패를 즉시 폐기하고, 뒤늦게 완료된 구 세대
     * `decode()` 결과나 예외도 현재 세대와 다르면 무시한다.
     */
    internal class GenerationResults {
        private val lock = Any()
        @Volatile var generation: Int = 0
            private set
        private val texts = ArrayList<String>()
        private var failure: Throwable? = null

        fun switchTo(newGen: Int): Boolean = synchronized(lock) {
            if (newGen == generation) return false
            generation = newGen
            texts.clear()
            failure = null
            true
        }

        fun hasFailure(gen: Int): Boolean = synchronized(lock) {
            gen == generation && failure != null
        }

        fun previousText(gen: Int): String? = synchronized(lock) {
            if (gen != generation) null else texts.joinToString(" ")
        }

        fun appendText(gen: Int, text: String): Boolean = synchronized(lock) {
            if (gen != generation) return false
            if (text.isNotEmpty()) texts.add(text)
            true
        }

        fun recordFailure(gen: Int, t: Throwable): Boolean = synchronized(lock) {
            if (gen != generation) return false
            failure = t
            true
        }

        fun snapshotResult(): String? = synchronized(lock) {
            if (failure != null) null else texts.joinToString(" ").trim()
        }
    }

    private var pieceStart = 0      // sample where the pending piece begins
    private var scanFrom = 0        // first frame not yet checked for a cut
    private val results = GenerationResults()
    private val queue = Channel<Piece>(Channel.UNLIMITED)
    private var scanner: Job? = null
    private var worker: Job? = null
    private val model = OnDeviceStt.resolveModel(context, settings.sttModel)
    private val s = settings.copy(sttModel = model)
    private var pieces = 0
    // Audio sent to the decoder and audio it has finished, for [TranscribeProgress].
    private val queuedSamples = java.util.concurrent.atomic.AtomicLong()
    private val doneSamples = java.util.concurrent.atomic.AtomicLong()

    private fun enqueue(p: Piece) {
        queuedSamples.addAndGet((p.range.last + 1 - p.range.first).toLong())
        queue.trySend(p)
    }

    fun start() {
        recorder.attachStreaming()
        worker = scope.launch(Dispatchers.Default) {
            for (p in queue) {
                if (p.gen != results.generation || results.hasFailure(p.gen)) {
                    doneSamples.addAndGet((p.range.last + 1 - p.range.first).toLong())
                    continue
                }
                try {
                    decode(p)
                } catch (t: Throwable) {
                    if (results.recordFailure(p.gen, t)) {
                        Log.w(TAG, "piece failed", t)
                    } else {
                        Log.i(TAG, "ignoring failure from stale generation ${p.gen} != ${results.generation}", t)
                    }
                }
                val sec = (p.range.last + 1 - p.range.first) / SR.toFloat()
                doneSamples.addAndGet((p.range.last + 1 - p.range.first).toLong())
                TranscribeProgress.pieceDone(sec)
            }
        }
        scanner = scope.launch(Dispatchers.Default) {
            while (isActive && recorder.isRecording) {
                scan()
                delay(250)
            }
        }
    }

    private fun resetForGeneration(gen: Int) {
        if (!results.switchTo(gen)) return
        energies.clear()
        energyHist.clear()
        vadFrames?.clear()
        vadSpeechCount = 0
        lastEnergyCount = 0
        lastVadCount = 0
        pieceStart = 0
        scanFrom = 0
        vadScanFrom = 0
        pieces = 0
        loudCuts = 0
        vadCuts = 0
        currentLevel = 0f
        trustVad = false
        quietRun = 0
    }

    private fun scan() {
        for (attempt in 0..1) {
            val gen = recorder.streamGeneration
            resetForGeneration(gen)
            val len = recorder.rawLength()
            val have = energies.size * FRAME
            if (len - have >= FRAME) {
                val slice = recorder.gatedCopySnapshot(have, len - (len - have) % FRAME)
                if (slice.generation != results.generation) {
                    resetForGeneration(slice.generation)
                    continue
                }
                val pcm = slice.samples
                var off = 0
                while (off + FRAME <= pcm.size) {
                    if (quiet != null) {
                        quiet.feedPcm(pcm, off, FRAME, have + off + FRAME)
                        quietRun = if (quiet.lastFrameSpeech) quietRun + 1 else 0
                        energies.add(if (quietRun >= QUIET_SPEECH_RUN) 1f else 0f)
                    } else {
                        val e = rms(pcm, off, off + FRAME)
                        energies.add(e)
                        energyHist.add(e)
                    }
                    off += FRAME
                }
            }
            if (recorder.streamGeneration != results.generation) {
                resetForGeneration(recorder.streamGeneration)
                continue
            }
            if (vadFrames != null) {
                val fromFrame = vadFrames.size
                val minChunk = (fromFrame * FRAME + FRAME / 2) / SileroVad.CHUNK
                val delta = recorder.speechFlagsSince(minChunk)
                if (delta != null) {
                    if (delta.generation != results.generation) {
                        resetForGeneration(delta.generation)
                        continue
                    }
                    val totalFrames = delta.totalChunks * SileroVad.CHUNK / FRAME
                    for (f in fromFrame until totalFrames) {
                        val idx = (f * FRAME + FRAME / 2) / SileroVad.CHUNK - delta.baseChunk
                        if (idx in delta.flags.indices && delta.flags[idx]) {
                            vadFrames.add(1f)
                            vadSpeechCount++
                        } else {
                            vadFrames.add(0f)
                        }
                    }
                }
            }
            val energyChanged = energies.size != lastEnergyCount
            val vadChanged = (vadFrames?.size ?: 0) != lastVadCount
            val lvl = if (quiet != null) {
                1f
            } else if (energyChanged) {
                energyHist.percentile95()
            } else {
                currentLevel
            }
            currentLevel = lvl
            if (vadFrames != null && (energyChanged || vadChanged)) {
                val thr = maxOf(lvl * 0.1f, 1e-4f)
                trustVad = vadTrusted(energyHist.countGreaterThan(thr), vadSpeechCount)
            }
            lastEnergyCount = energies.size
            lastVadCount = vadFrames?.size ?: 0
            val curGen = results.generation
            while (true) {
                val c = if (quiet != null) {
                    findCut(energies, pieceStart, scanFrom, lvl, QUIET_PAUSE_S, relax = true)?.let { Cut(it.first, it.second, false) }
                } else {
                    pickCut(energies, vadFrames, pieceStart, scanFrom, vadScanFrom, lvl)
                } ?: break
                enqueue(Piece(pieceStart until c.sample, gen = curGen))
                pieces++
                if (c.byVad) vadCuts++ else loudCuts++
                pieceStart = c.sample
                scanFrom = c.nextFrame
                vadScanFrom = c.nextFrame
            }
            // Frames already checked can't start a new qualifying run on their own; keep a pause
            // that is still growing (findCut walks back over it).
            scanFrom = maxOf(scanFrom, energies.size)
            if (vadFrames != null) vadScanFrom = maxOf(vadScanFrom, vadFrames.size)
            break
        }
    }

    private suspend fun decode(p: Piece) {
        val r = p.range
        val slice = recorder.gatedCopySnapshot(r.first, r.last + 1)
        if (slice.generation != p.gen || p.gen != results.generation) return
        val pcm = slice.samples
        val samples = WavIo.toFloats(pcm)
        if (quiet != null) {
            if (!QuietSpeechDetector.hasSpeech(samples)) return
        } else {
            val lvl = currentLevel
            var voiced = 0
            var off = 0
            while (off + FRAME <= pcm.size) {
                if (rms(pcm, off, off + FRAME) > maxOf(lvl * 0.1f, 1e-4f)) voiced += FRAME
                off += FRAME
            }
            skipReasonForSpeechChunks(
                voiced,
                recorder.countSpeechChunksInRange(r.first, r.last + 1),
                trustVad,
            )?.let {
                Log.i(TAG, "piece ${"%.1f".format(pcm.size / SR.toFloat())}s skipped: $it")
                return
            }
        }
        val prevText = results.previousText(p.gen) ?: return
        val t0 = System.nanoTime()
        val isWhisper = WhisperModelManager.model(model).engine == SpeechEngine.WHISPER
        val text = OnDeviceStt.transcribe(
            context,
            s,
            samples,
            biasPrompt = if (isWhisper) bias() else null,
            previousText = if (isWhisper) prevText else null,
        ).trim()
        val ms = (System.nanoTime() - t0) / 1_000_000
        TranscribeProgress.record(model, pcm.size / SR.toFloat(), ms)
        if (p.gen != results.generation) {
            Log.i(TAG, "piece ${"%.1f".format(pcm.size / SR.toFloat())}s -> ${ms}ms (discarded stale gen ${p.gen} != ${results.generation})")
            return
        }
        if (dropsQuietTailHallucination(text, p.quietVoicedSamples, p.isQuietTail)) {
            Log.i(TAG, "piece ${"%.1f".format(pcm.size / SR.toFloat())}s -> ${ms}ms (dropped quiet tail hallucination: ${text.length} chars, voiced ${"%.2f".format(p.quietVoicedSamples / SR.toFloat())}s)")
            return
        }
        if (!results.appendText(p.gen, text)) {
            Log.i(TAG, "piece ${"%.1f".format(pcm.size / SR.toFloat())}s -> ${ms}ms (discarded stale gen ${p.gen} != ${results.generation})")
            return
        }
        Log.i(TAG, "piece ${"%.1f".format(pcm.size / SR.toFloat())}s -> ${ms}ms" +
            if (p.isQuietTail) " (quiet tail voiced ${"%.2f".format(p.quietVoicedSamples / SR.toFloat())}s)" else "")
    }

    /**
     * Call after the recorder has stopped. Decodes what is left and returns the whole text, or
     * null if any piece failed — the caller then decodes the full take the old way.
     */
    suspend fun finish(): String? {
        try {
            scanner?.cancel()
            scanner?.join()
            scan()
            // The take ends with the auto-stop wait (1.6–5s of silence). Encoder time grows with clip
            // length, so decoding that silence was most of the wait after stop on Turbo, and silence
            // is where Whisper invents text. Keep a short margin after the last voiced frame.
            // Quiet mode keeps the whole tail, as its recorder trims nothing: the last whispered
            // syllables are the ones its speech test is likeliest to miss.
            // A spoken take ends where either test stops hearing a voice: over road noise the
            // loudness test hears one to the very end.
            val end = if (quiet != null) recorder.rawLength() else spokenTailEnd(
                energies = energies,
                vadFrames = vadFrames,
                trustVad = trustVad,
                pieceStart = pieceStart,
                rawEnd = recorder.rawLength(),
                lvl = currentLevel,
            )
            if (end > pieceStart) {
                val isQuietTail = quiet != null && pieces > 0
                val quietVoiced = if (isQuietTail) {
                    val fromF = (pieceStart / FRAME).coerceIn(0, energies.size)
                    val toF = ((end + FRAME - 1) / FRAME).coerceIn(fromF, energies.size)
                    (fromF until toF).count { energies[it] >= 0.5f } * FRAME
                } else 0
                enqueue(Piece(pieceStart until end, isQuietTail = isQuietTail, quietVoicedSamples = quietVoiced, gen = results.generation))
            }
            queue.close()
            // What is still to decode now that the user has stopped: the tail plus any piece queued
            // or in flight. The ring on the bubble estimates from this.
            TranscribeProgress.begin(model, (queuedSamples.get() - doneSamples.get()) / SR.toFloat(), android.os.SystemClock.uptimeMillis())
            val t0 = System.nanoTime()
            worker?.join()
            if (quiet != null) Log.i(TAG, "quiet pauses: ${pauseStats(energies)}")
            else {
                // Why a take was or was not cut, readable from a copied debug log: the loudness rule
                // needs pauses 26 dB under p95, the VAD rule a 0.3s pause once a piece is 11s long.
                Log.i(TAG, "levels: ${levelStats(energies)}, cuts: $loudCuts by loudness, $vadCuts by vad" +
                    (vadFrames?.let { ", vad ${if (trustVad) "trusted" else "not trusted"}, vad pauses: ${pauseStats(it)}" } ?: ""))
            }
            Log.i(TAG, "finished: ${pieces + 1} pieces, wait after stop ${(System.nanoTime() - t0) / 1_000_000}ms")
            return results.snapshotResult()
        } finally {
            recorder.releaseStreamingBuffers()
        }
    }

    fun cancel() {
        scanner?.cancel()
        queue.close()
        worker?.cancel()
        recorder.releaseStreamingBuffers()
    }
}
