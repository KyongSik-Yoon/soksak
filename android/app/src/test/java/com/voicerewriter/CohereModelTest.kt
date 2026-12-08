package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CohereModelTest {

    @Test
    fun `Cohere 2 Nano 모델은 NPU 지원 여부와 무관하게 항상 노출된다`() {
        val noNpu = WhisperModelManager.availableOn(null).map { it.id }
        assertTrue(WhisperModelManager.COHERE_NANO_MODEL in noNpu)
        assertEquals(SpeechEngine.SHERPA_COHERE, WhisperModelManager.model(WhisperModelManager.COHERE_NANO_MODEL).engine)
    }

    @Test
    fun `Cohere 2 Nano 필수 파일 목록에 ONNX 그래프와 외부 데이터 파일이 모두 포함된다`() {
        val m = WhisperModelManager.model(WhisperModelManager.COHERE_NANO_MODEL)
        assertEquals(
            listOf("encoder.onnx", "encoder.onnx.data", "decoder.onnx", "decoder.onnx.data", "tokens.txt"),
            LocalSherpaStt.requiredFiles(m),
        )
    }

    @Test
    fun `Cohere 언어 정규화는 14개 지원 언어를 유지하고 auto·미지원 언어는 ko로 폴백한다`() {
        for (lang in listOf("ko", "en", "ja", "zh", "fr", "de", "es", "vi", "ar")) {
            assertEquals(lang, LocalSherpaStt.cohereLanguage(lang))
        }
        assertEquals("ko", LocalSherpaStt.cohereLanguage("auto"))
        assertEquals("ko", LocalSherpaStt.cohereLanguage(""))
        assertEquals("ko", LocalSherpaStt.cohereLanguage("ru"))
        assertEquals("zh", LocalSherpaStt.cohereLanguage("zh-CN"))
    }

    @Test
    fun `Cohere 모델에는 QNN 문장부호 힌트가 적용되지 않는다`() {
        assertTrue(LocalSherpaStt.qnnHint(WhisperModelManager.COHERE_NANO_MODEL, "ko").isEmpty())
    }

    @Test
    fun `Cohere 28초 창 분할은 25초 녹음을 자르지 않고 60초 녹음을 조용한 구간에서 분할한다`() {
        val sr = 16_000
        val shortClip = FloatArray(25 * sr) { 0.1f }
        assertEquals(
            listOf(0 until shortClip.size),
            LocalSherpaStt.windows(shortClip, sr, maxWindowSec = LocalSherpaStt.COHERE_WINDOW_S, minWindowSec = 18.0),
        )

        val longClip = FloatArray(60 * sr) { 0.1f }
        for (s in listOf(22, 44)) for (i in s * sr until s * sr + sr / 2) longClip[i] = 0f
        val w = LocalSherpaStt.windows(longClip, sr, maxWindowSec = LocalSherpaStt.COHERE_WINDOW_S, minWindowSec = 18.0)
        assertEquals(3, w.size)
        assertEquals(0, w.first().first)
        assertEquals(longClip.size - 1, w.last().last)
        assertTrue(w.all { it.count() <= (LocalSherpaStt.COHERE_WINDOW_S * sr).toInt() })
        assertTrue(w[0].last + 1 in 22 * sr..22 * sr + sr / 2)
    }

    @Test
    fun `NPU 폴백 CPU 모델 선택은 기존대로 Whisper 모델만 대상으로 삼는다`() {
        val cohere = WhisperModelManager.COHERE_NANO_MODEL
        assertEquals(null, OnDeviceStt.pickCpuFallbackModel(preferFast = false) { it == cohere })
        assertFalse(WhisperModelManager.model(cohere).engine == SpeechEngine.WHISPER)
    }
}
