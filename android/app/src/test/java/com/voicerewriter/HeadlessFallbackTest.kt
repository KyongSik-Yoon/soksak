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

    @Test fun `기록 유지가 꺼져 있으면 PendingAudio를 디스크에 영구 저장하지 않는다`() {
        assertTrue(HeadlessDictation.shouldPersistPending(keepHistory = true))
        assertFalse(HeadlessDictation.shouldPersistPending(keepHistory = false))
    }

    @Test fun `타 앱 마이크 점유로 무음화된 경우 FGS 시트 폴백으로 분류하지 않는다`() {
        assertFalse(HeadlessDictation.shouldFallbackToSheetOnSilentMic(isClientSilenced = true))
        assertTrue(HeadlessDictation.shouldFallbackToSheetOnSilentMic(isClientSilenced = false))
    }
}
