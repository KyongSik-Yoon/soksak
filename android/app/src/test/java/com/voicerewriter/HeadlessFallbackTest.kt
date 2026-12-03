package com.voicerewriter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadlessFallbackTest {

    @Test fun `스트리밍 예외나 1초 이상 오디오의 빈 결과는 전체 재디코드로 폴백한다`() {
        assertTrue(HeadlessDictation.shouldFallbackWholeTake(null, 8000))
        assertTrue(HeadlessDictation.shouldFallbackWholeTake("", HeadlessDictation.STREAM_FALLBACK_MIN_SAMPLES))
        assertTrue(HeadlessDictation.shouldFallbackWholeTake("   ", AudioRecorder.SAMPLE_RATE * 8))

        assertFalse(HeadlessDictation.shouldFallbackWholeTake("", HeadlessDictation.STREAM_FALLBACK_MIN_SAMPLES - 1))
        assertFalse(HeadlessDictation.shouldFallbackWholeTake("안녕", AudioRecorder.SAMPLE_RATE * 8))
    }
}
