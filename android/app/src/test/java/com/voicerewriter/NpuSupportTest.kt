package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NpuSupportTest {
    @Test fun snapdragon8EliteGen5IsSupported() {
        assertTrue(NpuSupport.supports("QTI", "SM8850"))
        assertTrue(NpuSupport.supports("QTI", "sm8850-ac"))
    }

    @Test fun snapdragon8EliteIsSupportedAsItsOwnChip() {
        // Galaxy Z Fold7. Its bundles and HTP libraries (v79) differ from SM8850's.
        assertEquals(NpuSupport.SM8750, NpuSupport.socOf("QTI", "SM8750-AC"))
        assertEquals(NpuSupport.SM8850, NpuSupport.socOf("QTI", "SM8850"))
    }

    @Test fun eachChipSeesOnlyTheNpuModelsBuiltForIt() {
        fun npu(soc: String?) = WhisperModelManager.availableOn(soc).filter { it.engine.isNpu }.map { it.id }
        assertEquals(listOf(WhisperModelManager.COHERE_NANO_NPU_MODEL, WhisperModelManager.TURBO_NPU_MODEL), npu(NpuSupport.SM8850))
        assertEquals(listOf(WhisperModelManager.COHERE_NANO_NPU_MODEL, WhisperModelManager.TURBO_NPU_MODEL), npu(NpuSupport.SM8750))
        assertEquals(emptyList<String>(), npu(null))
    }

    @Test fun otherChipsAreNot() {
        assertFalse(NpuSupport.supports("QTI", "SM8650")) // needs the v75 skel and its own bundles
        assertFalse(NpuSupport.supports("Samsung", "s5e9965")) // Exynos
        assertFalse(NpuSupport.supports("QTI", null))
    }
}

class QnnWindowsTest {
    private val sr = 16_000

    @Test fun shortAudioIsOneWindow() {
        val a = FloatArray(10 * sr) { 0.1f }
        assertEquals(listOf(0 until a.size), LocalSherpaStt.windows(a))
    }

    @Test fun longAudioIsCutAtTheQuietestSpotAndCoversEverything() {
        // 36s of "speech" with silent gaps at 12s and 24s.
        val a = FloatArray(36 * sr) { 0.1f }
        for (s in listOf(12, 24)) for (i in s * sr until s * sr + sr / 2) a[i] = 0f
        val w = LocalSherpaStt.windows(a)
        assertEquals(3, w.size)
        assertEquals(0, w.first().first)
        assertEquals(a.size - 1, w.last().last)
        for (i in 1 until w.size) assertEquals(w[i - 1].last + 1, w[i].first)
        assertTrue(w.all { it.count() <= (LocalSherpaStt.QNN_WINDOW_S * sr).toInt() })
        // The first cut lands inside the 12s gap.
        assertTrue(w[0].last + 1 in 12 * sr..12 * sr + sr / 2)
    }

    /** What sherpa's QNN decoder allows, two frames short to allow for the feature count. */
    private fun textTokenLimit(samples: Int): Int = ((samples / 160 - 2) / 100.0 * 6).toInt() - 4

    @Test fun everyWindowGetsRoomForFastSpeech() {
        // The reported case: without padding a 3s clip allows 14 tokens and loses its last syllables.
        assertTrue(textTokenLimit(3 * sr) <= 14)
        for (s in listOf(0.5, 1.0, 3.0, 5.0, LocalSherpaStt.QNN_WINDOW_S)) {
            val n = (s * sr).toInt()
            val padded = LocalSherpaStt.paddedForTokenBudget(FloatArray(n) { 0.1f })
            assertTrue("$s s", textTokenLimit(padded.size) >= (s * 12).toInt())
            assertTrue("$s s fits the 30s input", padded.size <= 30 * sr)
        }
    }

    @Test fun hintTokensDoNotEatIntoTheSpeechBudget() {
        val hint = LocalSherpaStt.qnnHint(WhisperModelManager.MEDIUM_NPU_MODEL, "ko").size
        assertTrue(hint > 0)
        for (s in listOf(0.5, 3.0, LocalSherpaStt.QNN_WINDOW_S)) {
            val n = (s * sr).toInt()
            val padded = LocalSherpaStt.paddedForTokenBudget(FloatArray(n) { 0.1f }, hintTokens = hint)
            assertTrue("$s s", textTokenLimit(padded.size) - hint >= (s * 12).toInt())
            assertTrue("$s s fits the 30s input", padded.size <= 30 * sr)
        }
    }

    @Test fun hintIsForKoreanOnTheNpuModelsOnly() {
        assertTrue(LocalSherpaStt.qnnHint(WhisperModelManager.SMALL_ACFT_MODEL, "ko").isEmpty())
        assertTrue(LocalSherpaStt.qnnHint(WhisperModelManager.MEDIUM_NPU_MODEL, "en").isEmpty())
        assertTrue(LocalSherpaStt.qnnHint(WhisperModelManager.TURBO_NPU_MODEL, "en").isEmpty())
    }

    @Test fun turboHintStartsOneTokenHigher() {
        // large-v3's vocabulary has one more language, so <|startofprev|> moved from 50361 to 50362.
        val medium = LocalSherpaStt.qnnHint(WhisperModelManager.MEDIUM_NPU_MODEL, "ko")
        val turbo = LocalSherpaStt.qnnHint(WhisperModelManager.TURBO_NPU_MODEL, "ko")
        assertEquals(50361, medium.first())
        assertEquals(50362, turbo.first())
        assertEquals(medium.drop(1), turbo.drop(1))
    }

    @Test fun onlyTheHintsSilenceOutputCountsAsEcho() {
        assertTrue(LocalSherpaStt.isHintEcho("네."))
        assertTrue(LocalSherpaStt.isHintEcho("네, 알겠습니다."))
        assertFalse(LocalSherpaStt.isHintEcho("네, 정말 감사합니다."))
    }

    @Test
    fun `quiet mode drops the hint's own words even when a sound passed for speech`() {
        assertTrue(LocalSherpaStt.dropsEcho("네, 알겠어.", quiet = true) { true })
        // Outside quiet mode Silero judges the audio, and other short answers always go by it.
        assertFalse(LocalSherpaStt.dropsEcho("네, 알겠어.", quiet = false) { true })
        assertTrue(LocalSherpaStt.dropsEcho("네, 알겠어.", quiet = false) { false })
        assertFalse(LocalSherpaStt.dropsEcho("네.", quiet = true) { true })
        assertTrue(LocalSherpaStt.dropsEcho("네.", quiet = true) { false })
        assertFalse(LocalSherpaStt.dropsEcho("일회성 네, 알겠어.", quiet = true) { false })
    }

    @Test fun theHintOverSpeechIsDecodedAgainOutsideQuietMode() {
        assertTrue(LocalSherpaStt.retriesEcho("네, 알겠어.", quiet = false) { true })
        assertFalse(LocalSherpaStt.retriesEcho("네, 알겠어.", quiet = false) { false })
        assertFalse(LocalSherpaStt.retriesEcho("네, 알겠어.", quiet = true) { true })
        // Shorter answers are likelier said; they go by the audio as before.
        assertFalse(LocalSherpaStt.retriesEcho("네.", quiet = false) { true })
        assertFalse(LocalSherpaStt.retriesEcho("네, 알겠어. 그럼 시작하자.", quiet = false) { true })
    }

    @Test fun strayVadFramesAreNotSpeech() {
        assertFalse(SileroVad.enoughSpeech(listOf(0.9f, 0.1f, 0.9f, 0.1f)))
        assertFalse(SileroVad.enoughSpeech(listOf(0.9f, 0.1f, 0.9f, 0.1f, 0.9f, 0.2f, 0.8f)))
        assertTrue(SileroVad.enoughSpeech(listOf(0.1f, 0.9f, 1f, 0.6f)))
    }

    @Test fun paddingOnlyAppendsSilence() {
        val a = FloatArray(3 * sr) { 0.1f }
        val padded = LocalSherpaStt.paddedForTokenBudget(a)
        assertTrue(padded.size > a.size)
        assertTrue(a.indices.all { padded[it] == a[it] })
        assertTrue((a.size until padded.size).all { padded[it] == 0f })
    }

    @Test fun npuModelsOnlyListedWhenSupported() {
        // JVM tests: Build.SOC_MODEL is null, so the NPU model is hidden.
        assertFalse(WhisperModelManager.available().any { it.engine.isNpu })
        assertFalse(WhisperModelManager.MODELS.any { it.id == WhisperModelManager.MEDIUM_NPU_MODEL })
        assertTrue(WhisperModelManager.MODELS.any { it.id == WhisperModelManager.COHERE_NANO_NPU_MODEL })
        assertTrue(WhisperModelManager.MODELS.any { it.id == WhisperModelManager.TURBO_NPU_MODEL })
    }

    @Test fun turboNpuIsTheFallbackOfLastResort() {
        // OnDeviceStt.pick falls back to the last downloaded model in MODELS: the strongest one.
        assertEquals(WhisperModelManager.TURBO_NPU_MODEL, WhisperModelManager.MODELS.last().id)
    }
}
