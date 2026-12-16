package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CohereMelFbankTest {

    @Test
    fun `디지털 무음 입력은 신호 없음으로 판정되고 모든 값이 0으로 채워진다`() {
        val silence = FloatArray(16_000) { 0f }
        val res = CohereMelFbank.compute(silence, fixedFrames = 200)
        assertEquals(100, res.validFrames)
        assertFalse(res.hasSignal)
        assertTrue(res.mel.all { it == 0f })
    }

    @Test
    fun `사인파 입력은 유효 프레임 이후가 0으로 패딩되고 채널별 평균이 0에 가깝다`() {
        val samples = FloatArray(16_000) { i ->
            (0.2 * sin(2.0 * PI * 440.0 * i / 16_000.0) + 0.1 * sin(2.0 * PI * 1200.0 * i / 16_000.0)).toFloat()
        }
        val fixedFrames = 200
        val res = CohereMelFbank.compute(samples, fixedFrames = fixedFrames, channelFirst = true)
        assertEquals(100, res.validFrames)
        assertTrue(res.hasSignal)
        assertEquals(CohereMelFbank.NUM_MELS * fixedFrames, res.mel.size)

        for (m in 0 until CohereMelFbank.NUM_MELS) {
            val base = m * fixedFrames
            var sum = 0.0
            for (t in 0 until res.validFrames) sum += res.mel[base + t]
            assertTrue("channel $m mean=$sum", abs(sum / res.validFrames) < 1e-4)
            for (t in res.validFrames until fixedFrames) {
                assertEquals(0f, res.mel[base + t], 0f)
            }
        }
    }

    @Test
    fun `HuggingFace CohereAsrFeatureExtractor 골든 출력과 소수점 오차 내에서 일치한다`() {
        val samples = FloatArray(16_000) { i ->
            (0.2 * sin(2.0 * PI * 440.0 * i / 16_000.0) + 0.1 * sin(2.0 * PI * 1200.0 * i / 16_000.0)).toFloat()
        }
        val fixedFrames = 120
        val res = CohereMelFbank.compute(samples, fixedFrames = fixedFrames, channelFirst = true)
        assertEquals(100, res.validFrames)
        // transformers CohereAsrFeatureExtractor(dither=0.0) 기준 실측 골든 값
        val golden = listOf(
            Triple(0, 0, 7.738030f),
            Triple(0, 50, -0.369005f),
            Triple(10, 50, -0.219005f),
            Triple(32, 25, 0.524024f),
            Triple(64, 75, -0.168285f),
            Triple(127, 99, 2.553357f),
        )
        for ((m, t, expected) in golden) {
            val actual = res.mel[m * fixedFrames + t]
            assertEquals("mel[$m,$t] expected=$expected actual=$actual", expected, actual, 2e-3f)
        }
    }

    @Test
    fun `channelFirst와 timeFirst 출력이 정확히 전치 관계다`() {
        val samples = FloatArray(8_000) { i ->
            (0.15 * sin(2.0 * PI * 600.0 * i / 16_000.0)).toFloat()
        }
        val fixedFrames = 80
        val cf = CohereMelFbank.compute(samples, fixedFrames = fixedFrames, channelFirst = true)
        val tf = CohereMelFbank.compute(samples, fixedFrames = fixedFrames, channelFirst = false)
        assertEquals(cf.validFrames, tf.validFrames)
        for (m in 0 until CohereMelFbank.NUM_MELS) {
            for (t in 0 until fixedFrames) {
                assertEquals(cf.mel[m * fixedFrames + t], tf.mel[t * CohereMelFbank.NUM_MELS + m], 1e-6f)
            }
        }
    }
}
