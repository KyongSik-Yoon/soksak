package com.voicerewriter

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [KaldiFbank] 프레임 수 경계, CMN 평균, 주파수 대역 에너지 분리 검증 테스트. */
class KaldiFbankTest {
    @Test fun `frame count obeys snipEdges boundaries`() {
        assertEquals(0, KaldiFbank.frameCount(0))
        assertEquals(0, KaldiFbank.frameCount(399))
        assertEquals(1, KaldiFbank.frameCount(400))
        assertEquals(1, KaldiFbank.frameCount(559))
        assertEquals(2, KaldiFbank.frameCount(560))
        assertEquals(98, KaldiFbank.frameCount(16_000))
    }

    @Test fun `too short input returns empty features`() {
        val out = KaldiFbank.compute(FloatArray(399))
        assertEquals(0, out.size)
    }

    @Test fun `sine wave produces zero-mean CMN features and distinguishes frequency bands`() {
        // 전반 0.5초는 200Hz 저음, 후반 0.5초는 2500Hz 고음으로 구성해 CMN 적용 후 대역 반전을 검증한다.
        val sr = KaldiFbank.SAMPLE_RATE
        val n = sr
        val half = n / 2
        val wav = FloatArray(n) { i ->
            val hz = if (i < half) 200.0 else 2500.0
            (0.5 * sin(2.0 * PI * hz * i / sr)).toFloat()
        }

        val feats = KaldiFbank.compute(wav)
        val numFrames = KaldiFbank.frameCount(n)
        assertEquals(numFrames * KaldiFbank.NUM_BINS, feats.size)

        // 유한값 및 채널별 전역 평균(CMN) ≈ 0 검증
        for (b in 0 until KaldiFbank.NUM_BINS) {
            var sum = 0.0
            for (t in 0 until numFrames) {
                val v = feats[t * KaldiFbank.NUM_BINS + b]
                assertTrue("NaN/Inf detected at frame=$t bin=$b", v.isFinite())
                sum += v
            }
            val mean = sum / numFrames
            assertTrue("CMN mean for bin $b should be ~0, got $mean", abs(mean) < 1e-4)
        }

        // 전반부 프레임(0..30)에서는 저역(bin 4..10)이 중고역(bin 40..50)보다 크고, 후반부(60..90)에서는 반대여야 함
        var earlyLow = 0.0
        var earlyHigh = 0.0
        for (t in 5 until 35) {
            for (b in 4..10) earlyLow += feats[t * KaldiFbank.NUM_BINS + b]
            for (b in 40..50) earlyHigh += feats[t * KaldiFbank.NUM_BINS + b]
        }
        var lateLow = 0.0
        var lateHigh = 0.0
        for (t in 60 until 90) {
            for (b in 4..10) lateLow += feats[t * KaldiFbank.NUM_BINS + b]
            for (b in 40..50) lateHigh += feats[t * KaldiFbank.NUM_BINS + b]
        }
        assertTrue("200Hz 구간에서 저역 에너지가 더 커야 함: $earlyLow vs $earlyHigh", earlyLow > earlyHigh)
        assertTrue("2500Hz 구간에서 중고역 에너지가 더 커야 함: $lateHigh vs $lateLow", lateHigh > lateLow)
    }

    @Test fun `희소 Mel 필터와 스크래치 재사용 출력이 기존 밀집 80x256 기준 구현과 1e-5 이내로 일치한다`() {
        val sr = KaldiFbank.SAMPLE_RATE
        val wav = FloatArray(sr) { i ->
            val t = i.toDouble() / sr
            (0.35 * sin(2.0 * PI * 320.0 * t) +
                0.25 * sin(2.0 * PI * 1450.0 * t) +
                0.15 * sin(2.0 * PI * 4200.0 * t) +
                0.05 * cos(2.0 * PI * 6800.0 * t)).toFloat()
        }

        val actual = KaldiFbank.compute(wav)
        val expected = denseReferenceCompute(wav)
        assertEquals(expected.size, actual.size)

        var maxDiff = 0f
        for (i in expected.indices) {
            maxDiff = max(maxDiff, abs(expected[i] - actual[i]))
        }
        assertTrue("희소 Mel 필터 수치 오차가 1e-5 이하여야 함: maxDiff=$maxDiff", maxDiff < 1e-5f)

        // 길이가 다른 연속 호출에서 ThreadLocal 스크래치 상태가 오염되지 않는지 확인한다.
        val shortSlice = KaldiFbank.compute(wav, offset = 123, length = 2000)
        val shortRef = denseReferenceCompute(wav.copyOfRange(123, 2123))
        assertEquals(shortRef.size, shortSlice.size)
        var sliceMaxDiff = 0f
        for (i in shortRef.indices) {
            sliceMaxDiff = max(sliceMaxDiff, abs(shortRef[i] - shortSlice[i]))
        }
        assertTrue("연속 부분 호출 오차가 1e-5 이하여야 함: sliceMaxDiff=$sliceMaxDiff", sliceMaxDiff < 1e-5f)
    }

    /** 최적화 이전 밀집 80x256 Mel 필터 루프와 동일한 기준 구현. */
    private fun denseReferenceCompute(samples: FloatArray): FloatArray {
        val frameLen = KaldiFbank.FRAME_LEN
        val frameShift = KaldiFbank.FRAME_SHIFT
        val fftSize = KaldiFbank.FFT_SIZE
        val numBins = KaldiFbank.NUM_BINS
        val preemph = 0.97f
        val energyFloor = 1.1920929e-7f
        val numFrames = KaldiFbank.frameCount(samples.size)
        if (numFrames <= 0) return FloatArray(0)

        val povey = FloatArray(frameLen) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / (frameLen - 1).toDouble())).pow(0.85).toFloat()
        }
        val half = fftSize / 2
        val melLow = 1127.0 * ln(1.0 + 20.0 / 700.0)
        val melHigh = 1127.0 * ln(1.0 + 7600.0 / 700.0)
        val binFreq = KaldiFbank.SAMPLE_RATE.toDouble() / fftSize
        val centers = DoubleArray(numBins + 2) { m ->
            val mel = melLow + (melHigh - melLow) * m / (numBins + 1)
            700.0 * (exp(mel / 1127.0) - 1.0)
        }
        val denseFilters = Array(numBins) { m ->
            val left = centers[m]
            val center = centers[m + 1]
            val right = centers[m + 2]
            FloatArray(half) { k ->
                val f = k * binFreq
                max(0.0, min((f - left) / (center - left), (right - f) / (right - center))).toFloat()
            }
        }

        val out = FloatArray(numFrames * numBins)
        val mean = DoubleArray(numBins)
        for (t in 0 until numFrames) {
            val start = t * frameShift
            var dcSum = 0.0
            for (i in 0 until frameLen) dcSum += samples[start + i]
            val dc = (dcSum / frameLen).toFloat()

            val re = FloatArray(fftSize)
            var prev = samples[start] - dc
            re[0] = prev * (1.0f - preemph) * povey[0]
            for (i in 1 until frameLen) {
                val cur = samples[start + i] - dc
                re[i] = (cur - preemph * prev) * povey[i]
                prev = cur
            }
            val im = FloatArray(fftSize)
            KaldiFbank.fft512(re, im)
            val power = FloatArray(half) { k -> re[k] * re[k] + im[k] * im[k] }
            val rowOff = t * numBins
            for (m in 0 until numBins) {
                var dot = 0f
                for (k in 0 until half) {
                    val wk = denseFilters[m][k]
                    if (wk != 0f) dot += power[k] * wk
                }
                val logE = ln(max(dot, energyFloor))
                out[rowOff + m] = logE
                mean[m] += logE.toDouble()
            }
        }
        for (m in 0 until numBins) mean[m] /= numFrames.toDouble()
        for (t in 0 until numFrames) {
            val rowOff = t * numBins
            for (m in 0 until numBins) out[rowOff + m] -= mean[m].toFloat()
        }
        return out
    }
}
