package com.voicerewriter

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Cohere Transcribe 2.0 Nano (NPU / QNN)용 NeMo/HuggingFace 호환 128채널 Log-Mel 특징 추출기.
 *
 * `transformers`의 `CohereAsrFeatureExtractor`와 동일한 수식으로 계산한다:
 * - `sampling_rate = 16000`, `n_fft = 512`, `win_length = 400`, `hop_length = 160`
 * - `preemphasis = 0.97`, 양쪽 `n_fft / 2 = 256` zero-pad (`center = true, pad_mode = "constant"`)
 * - 대칭 Hann 창(`periodic = false`), Slaney mel scale + Slaney area normalization (0..8000 Hz, 128 bins)
 * - `ln(mel + 2^-24)` 후 유효 프레임 기준 채널별(per-feature) 평균·표준편차(`N - 1`, `eps = 1e-5`) 정규화
 */
object CohereMelFbank {
    const val SAMPLE_RATE = 16_000
    const val N_FFT = 512
    const val WIN_LENGTH = 400
    const val HOP_LENGTH = 160
    const val NUM_MELS = 128
    private const val PREEMPH = 0.97f
    private const val EPSILON = 1e-5f
    private const val LOG_ZERO_GUARD = 5.960464477539063e-8f // 2^-24
    private const val WIN_PAD_LEFT = (N_FFT - WIN_LENGTH) / 2 // 56
    private const val CENTER_PAD = N_FFT / 2 // 256

    // Slaney mel scale 상수 (librosa / transformers.audio_utils.mel_filter_bank 동일)
    private const val F_SP = 200.0 / 3.0
    private const val MIN_LOG_HZ = 1000.0
    private const val MIN_LOG_MEL = MIN_LOG_HZ / F_SP // 15.0
    private val LOG_STEP = ln(6.4) / 27.0

    private val hannWindow = FloatArray(WIN_LENGTH) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (WIN_LENGTH - 1).toDouble())).toFloat()
    }

    private class SparseMelFilter(val startBin: Int, val weights: FloatArray)

    private class Scratch {
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val power = FloatArray(N_FFT / 2 + 1) // 0..256 (나이퀴스트 포함 257 bin)
    }

    private val scratchLocal = object : ThreadLocal<Scratch>() {
        override fun initialValue(): Scratch = Scratch()
    }

    private val melFilters: Array<SparseMelFilter> = buildSlaneyMelFilters()

    private fun hzToMelSlaney(hz: Double): Double =
        if (hz < MIN_LOG_HZ) hz / F_SP else MIN_LOG_MEL + ln(hz / MIN_LOG_HZ) / LOG_STEP

    private fun melToHzSlaney(mel: Double): Double =
        if (mel < MIN_LOG_MEL) mel * F_SP else MIN_LOG_HZ * exp(LOG_STEP * (mel - MIN_LOG_MEL))

    private fun buildSlaneyMelFilters(): Array<SparseMelFilter> {
        val numBins = N_FFT / 2 + 1 // 257
        val melMin = hzToMelSlaney(0.0)
        val melMax = hzToMelSlaney(SAMPLE_RATE / 2.0)
        val filterFreqs = DoubleArray(NUM_MELS + 2) { m ->
            melToHzSlaney(melMin + (melMax - melMin) * m / (NUM_MELS + 1))
        }
        val fftFreqs = DoubleArray(numBins) { k ->
            k.toDouble() * (SAMPLE_RATE / 2.0) / (numBins - 1)
        }
        return Array(NUM_MELS) { m ->
            val left = filterFreqs[m]
            val center = filterFreqs[m + 1]
            val right = filterFreqs[m + 2]
            val enorm = 2.0 / (right - left)
            val dense = FloatArray(numBins) { k ->
                val f = fftFreqs[k]
                val downSlope = (f - left) / (center - left)
                val upSlope = (right - f) / (right - center)
                (max(0.0, min(downSlope, upSlope)) * enorm).toFloat()
            }
            var first = -1
            var last = -1
            for (k in 0 until numBins) {
                if (dense[k] > 0f) {
                    if (first < 0) first = k
                    last = k
                }
            }
            if (first < 0) {
                SparseMelFilter(0, FloatArray(0))
            } else {
                SparseMelFilter(first, dense.copyOfRange(first, last + 1))
            }
        }
    }

    /** `CohereAsrFeatureExtractor` 유효 프레임 수: `floor(audioLength / hopLength)`. */
    fun validFrameCount(numSamples: Int): Int =
        if (numSamples <= 0) 0 else numSamples / HOP_LENGTH

    /**
     * 추출 결과.
     * - [mel]: `channelFirst = true`이면 `[128, fixedFrames]`, `false`이면 `[fixedFrames, 128]` 평탄 배열.
     * - [validFrames]: 실제 오디오에서 추출된 유효 프레임 수 (`0..fixedFrames`).
     * - [hasSignal]: 무음 단락 판정 (`sherpa-onnx`의 `kCohereSilenceFeatureAbsMax = 1.0f`와 동일 기준).
     */
    data class Result(
        val mel: FloatArray,
        val validFrames: Int,
        val hasSignal: Boolean,
    )

    /**
     * 16kHz 모노 PCM [samples]를 고정 길이 [fixedFrames]의 정규화 Log-Mel 배열로 변환한다.
     * 입력이 [fixedFrames]보다 길면 앞쪽 [fixedFrames] 프레임만 사용한다.
     */
    fun compute(
        samples: FloatArray,
        fixedFrames: Int,
        channelFirst: Boolean = true,
    ): Result {
        require(fixedFrames > 0) { "fixedFrames must be positive: $fixedFrames" }
        val out = FloatArray(NUM_MELS * fixedFrames)
        val rawFrames = validFrameCount(samples.size)
        val validFrames = min(rawFrames, fixedFrames)
        if (validFrames <= 0) return Result(out, 0, false)

        // Pre-emphasis (원본과 동일하게 유효 길이만 처리)
        val usedSamples = min(samples.size, validFrames * HOP_LENGTH + CENTER_PAD)
        val pre = FloatArray(usedSamples)
        pre[0] = samples[0]
        for (i in 1 until usedSamples) {
            pre[i] = samples[i] - PREEMPH * samples[i - 1]
        }

        // 중간 로그 멜 저장: [NUM_MELS, validFrames]
        val logMel = FloatArray(NUM_MELS * validFrames)
        val mean = DoubleArray(NUM_MELS)
        val scratch = scratchLocal.get()!!
        val re = scratch.re
        val im = scratch.im
        val power = scratch.power

        for (t in 0 until validFrames) {
            re.fill(0f)
            im.fill(0f)
            // center=True, pad_mode="constant"로 양쪽 256 패딩 + 400 창을 512 중앙(56..455)에 배치
            val frameStartInPadded = t * HOP_LENGTH
            for (i in 0 until WIN_LENGTH) {
                val fftIdx = WIN_PAD_LEFT + i
                val srcIdx = frameStartInPadded + fftIdx - CENTER_PAD
                if (srcIdx in 0 until usedSamples) {
                    re[fftIdx] = pre[srcIdx] * hannWindow[i]
                }
            }

            KaldiFbank.fft512(re, im)

            val numBins = N_FFT / 2 + 1
            for (k in 0 until numBins) {
                power[k] = re[k] * re[k] + im[k] * im[k]
            }

            for (m in 0 until NUM_MELS) {
                val f = melFilters[m]
                val w = f.weights
                val sb = f.startBin
                var dot = 0f
                for (j in w.indices) {
                    dot += power[sb + j] * w[j]
                }
                val lv = ln(dot + LOG_ZERO_GUARD)
                logMel[m * validFrames + t] = lv
                mean[m] += lv.toDouble()
            }
        }

        // 채널별 평균·표준편차(N - 1) 정규화 및 고정 버퍼 기록 (패딩 구간은 0.0 유지)
        val denom = max(1, validFrames - 1).toDouble()
        var absMax = 0f
        for (m in 0 until NUM_MELS) {
            val mu = mean[m] / validFrames.toDouble()
            val rowOff = m * validFrames
            var varSum = 0.0
            for (t in 0 until validFrames) {
                val d = logMel[rowOff + t].toDouble() - mu
                varSum += d * d
            }
            val invStd = (1.0 / (sqrt(varSum / denom) + EPSILON.toDouble())).toFloat()
            val muF = mu.toFloat()
            if (channelFirst) {
                val dstOff = m * fixedFrames
                for (t in 0 until validFrames) {
                    val v = (logMel[rowOff + t] - muF) * invStd
                    out[dstOff + t] = v
                    val av = if (v < 0f) -v else v
                    if (av > absMax) absMax = av
                }
            } else {
                for (t in 0 until validFrames) {
                    val v = (logMel[rowOff + t] - muF) * invStd
                    out[t * NUM_MELS + m] = v
                    val av = if (v < 0f) -v else v
                    if (av > absMax) absMax = av
                }
            }
        }

        return Result(out, validFrames, hasSignal = absMax > 1.0f)
    }
}
