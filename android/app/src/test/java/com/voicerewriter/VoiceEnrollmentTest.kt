package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEnrollmentTest {
    private fun unit(vararg v: Float): FloatArray = VoiceEnrollment.mean(listOf(v))

    @Test fun meanIsNormalised() {
        val m = VoiceEnrollment.mean(listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)))
        assertEquals(0.7071f, m[0], 1e-3f)
        assertEquals(0.7071f, m[1], 1e-3f)
    }

    @Test fun outlierIsTheOneThatDiffers() {
        val me1 = unit(1f, 0.1f, 0f)
        val me2 = unit(1f, -0.1f, 0.05f)
        val tv = unit(0f, 0.2f, 1f)
        val worst = VoiceEnrollment.leastConsistent(listOf(me1, tv, me2))!!
        assertEquals(1, worst.index)
        assertTrue(worst.similarity < VoiceEnrollment.CONSISTENCY_MIN)
    }

    @Test fun consistentClipsPass() {
        val worst = VoiceEnrollment.leastConsistent(
            listOf(unit(1f, 0.1f, 0f), unit(1f, -0.1f, 0.05f), unit(0.9f, 0f, 0.1f)),
        )!!
        assertTrue(worst.similarity >= VoiceEnrollment.CONSISTENCY_MIN)
    }

    @Test fun oneClipHasNothingToCompare() {
        assertNull(VoiceEnrollment.leastConsistent(listOf(unit(1f, 0f))))
    }

    @Test fun picksTheBestScoringWindow() {
        // Best window starts at 30; hop 10 covers it.
        val st = VoiceEnrollment.bestWindowStart(100, 20, 10, 50) { s -> -kotlin.math.abs(s - 30).toFloat() }
        assertEquals(30, st)
    }

    @Test fun lastWindowIsAlwaysTried() {
        val seen = ArrayList<Int>()
        VoiceEnrollment.bestWindowStart(95, 20, 10, 50) { s -> seen.add(s); 0f }
        assertEquals(75, seen.last())
        assertEquals(0, seen.first())
    }

    @Test fun capsTheNumberOfWindows() {
        val seen = ArrayList<Int>()
        VoiceEnrollment.bestWindowStart(10_000, 100, 1, 10) { s -> seen.add(s); 0f }
        assertTrue("tried ${seen.size}", seen.size <= 10)
        assertEquals(9_900, seen.last())
    }

    @Test fun skipsWindowsWithoutAScore() {
        val st = VoiceEnrollment.bestWindowStart(100, 20, 10, 50) { s -> if (s == 40) 1f else null }
        assertEquals(40, st)
        assertNull(VoiceEnrollment.bestWindowStart(100, 20, 10, 50) { null })
        assertNull(VoiceEnrollment.bestWindowStart(10, 20, 10, 50) { 1f })
    }

    @Test fun `blendEmbeddings가 가중 평균을 L2 정규화해 반환한다`() {
        val existing = floatArrayOf(1f, 0f, 0f)
        val extra = floatArrayOf(0f, 1f, 0f)

        val blended = VoiceEnrollment.blendEmbeddings(existing, extra, weight = 0.25f)
        val norm = kotlin.math.sqrt(blended.sumOf { it.toDouble() * it.toDouble() })
        assertEquals(1.0, norm, 1e-4)
        // (0.75, 0.25, 0) 정규화 결과: 0.75 / sqrt(0.625) ~= 0.9487, 0.25 / sqrt(0.625) ~= 0.3162
        assertEquals(0.9487f, blended[0], 1e-3f)
        assertEquals(0.3162f, blended[1], 1e-3f)
        assertEquals(0f, blended[2], 1e-4f)
        assertTrue(VoiceEnrollment.cosine(blended, extra) > VoiceEnrollment.cosine(existing, extra))
        assertTrue(VoiceEnrollment.cosine(blended, existing) > VoiceEnrollment.cosine(blended, extra))
    }

    @Test fun `blendEmbeddings 가중치 경계값과 비정규화 입력을 처리한다`() {
        val existing = floatArrayOf(3f, 4f) // norm = 5 -> (0.6, 0.8)
        val extra = floatArrayOf(0f, 10f) // norm = 10 -> (0.0, 1.0)

        val keepExisting = VoiceEnrollment.blendEmbeddings(existing, extra, weight = 0f)
        assertEquals(0.6f, keepExisting[0], 1e-4f)
        assertEquals(0.8f, keepExisting[1], 1e-4f)

        val fullExtra = VoiceEnrollment.blendEmbeddings(existing, extra, weight = 1f)
        assertEquals(0f, fullExtra[0], 1e-4f)
        assertEquals(1f, fullExtra[1], 1e-4f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blendEmbeddings는 차원이 다르면 예외를 던진다`() {
        VoiceEnrollment.blendEmbeddings(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f, 0f))
    }
}
