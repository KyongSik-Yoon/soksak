package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * 설정 인덱스 실시간 요약과 온디바이스 전사 오류 문구 검증.
 */
class SettingsSummaryTest {

    private fun withLang(mode: String, block: () -> Unit) {
        val prev = I18n.mode
        I18n.mode = mode
        try {
            block()
        } finally {
            I18n.mode = prev
        }
    }

    @Test
    fun `녹음 및 입력 설정 요약은 켜진 옵션과 자동 중지 대기를 조합해 보여준다`() = withLang("ko") {
        assertEquals(
            "자동 중지 1.6초",
            dictationIndexSummary(quietMode = false, autoEnterSeconds = 0.0, vadAutoStop = true, autoStopSeconds = 1.6),
        )
        assertEquals(
            "조용히 말하기 · 자동 엔터 2초 · 자동 중지 3초",
            dictationIndexSummary(quietMode = true, autoEnterSeconds = 2.0, vadAutoStop = true, autoStopSeconds = 3.0),
        )
        assertEquals(
            "자동 중지 꺼짐",
            dictationIndexSummary(quietMode = false, autoEnterSeconds = 0.0, vadAutoStop = false, autoStopSeconds = 1.6),
        )
    }

    @Test
    fun `내 목소리 학습 요약은 등록 여부와 활성 차단 모드를 반영한다`() = withLang("ko") {
        assertEquals(
            "아직 등록되지 않음",
            voiceLockIndexSummary(profileReady = false, speakerGate = true, voiceIsolation = false),
        )
        assertEquals(
            "등록됨 · 상시 화자 게이트",
            voiceLockIndexSummary(profileReady = true, speakerGate = true, voiceIsolation = false),
        )
        assertEquals(
            "등록됨 · 내 목소리만",
            voiceLockIndexSummary(profileReady = true, speakerGate = true, voiceIsolation = true),
        )
        assertEquals(
            "등록됨 · 꺼짐",
            voiceLockIndexSummary(profileReady = true, speakerGate = false, voiceIsolation = false),
        )
    }

    @Test
    fun `개인정보 요약은 기록 보관 여부와 녹음 보관 기간을 반영한다`() = withLang("ko") {
        assertEquals("기록 보관 꺼짐", privacyIndexSummary(keepHistory = false, audioKeepDays = 30))
        assertEquals("기록 보관 · 30일", privacyIndexSummary(keepHistory = true, audioKeepDays = 30))
        assertEquals("기록 보관 · 계속", privacyIndexSummary(keepHistory = true, audioKeepDays = 0))
    }

    @Test
    fun `온디바이스 전사 오류 문구는 클라우드나 API 키 안내를 노출하지 않는다`() = withLang("ko") {
        assertEquals(
            "응답 시간이 초과됐어요. 다시 시도해 주세요.",
            friendlyTranscriptionError(SocketTimeoutException("timed out")),
        )
        assertEquals(
            "이 모델을 돌리기에 메모리가 부족해요. 설정에서 더 작은 모델을 선택해 보세요.",
            friendlyTranscriptionError(OutOfMemoryError("alloc failed")),
        )
        assertEquals(
            "변환에 실패했어요. 다시 시도해 주세요.",
            friendlyTranscriptionError(IllegalStateException("")),
        )
        assertEquals(
            "native decode failed",
            friendlyTranscriptionError(IllegalStateException("native decode failed")),
        )
    }

    @Test
    fun `버전 문자열은 정식 빌드 메타데이터와 구 dev 표기를 모두 읽기 좋게 변환한다`() {
        assertEquals("1.0.0 · build 208", prettyVersion("1.0.0+208"))
        assertEquals("1.6.0 · build 15", prettyVersion("1.6.0-dev.15"))
        assertEquals("1.0.0", prettyVersion("1.0.0"))
        assertEquals(
            "1.0.0+209",
            com.voicerewriter.patch.CodePatchRuntime.formatVersionName("1.0.0+208", 209),
        )
        assertEquals(
            "1.0.0+209",
            com.voicerewriter.patch.CodePatchRuntime.formatVersionName("1.0.0", 209),
        )
        assertEquals(
            "1.6.0+209",
            com.voicerewriter.patch.CodePatchRuntime.formatVersionName("1.6.0-dev.205", 209),
        )
    }
}
