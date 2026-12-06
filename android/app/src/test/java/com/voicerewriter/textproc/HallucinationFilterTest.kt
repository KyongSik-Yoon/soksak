package com.voicerewriter.textproc

import com.voicerewriter.DEFAULT_PROMPT_EXAMPLE
import org.junit.Assert.assertEquals
import org.junit.Test

class HallucinationFilterTest {
    private fun clean(t: String, glossary: String? = null) = HallucinationFilter.clean(t, DEFAULT_PROMPT_EXAMPLE, glossary)

    @Test fun dropsAnEchoOfTheStyleExample() {
        // Small ACFT on a 1s clip, 2026-11-09.
        assertEquals("", clean("정리한 다음 Claude Code로 테스트 돌려줘."))
    }

    @Test fun keepsShortRealWordsThatAlsoAppearInThePrompt() {
        assertEquals("테스트.", clean("테스트."))
    }

    @Test fun keepsSpeechThatOnlyOverlapsThePrompt() {
        val t = "worktree 정리한 다음에 빌드 다시 돌려줘."
        assertEquals(t, clean(t))
    }

    @Test fun dropsAnEchoOfTheGlossary() {
        assertEquals("", clean("용어: Kubernetes, ClickHouse", glossary = "용어: Kubernetes, ClickHouse, NATS"))
    }

    @Test fun dropsStockNewsLine() {
        // Turbo on the same clip.
        assertEquals("", clean("이 시각 세계였습니다."))
        assertEquals("", clean("MBC 뉴스 김철수입니다."))
    }

    @Test fun removesStockSentenceButKeepsTheRest() {
        assertEquals("PR 올려줘.", clean("PR 올려줘. 시청해주셔서 감사합니다."))
    }

    @Test fun leavesUntouchedTextExactlyAsIs() {
        assertEquals("Kotlin 2.1 버전으로 올려줘", clean("Kotlin 2.1 버전으로 올려줘"))
    }

    @Test fun keepsALongSentenceThatMentionsAStockPhrase() {
        val t = "유튜브 영상 끝에 나오는 구독과 좋아요 문구를 인식기에서 걸러내는 기능 만들어줘."
        assertEquals(t, clean(t))
    }

    @Test fun dropsWholePreviousTextEcho() {
        val prev = "어제 배포한 서버 로그를 먼저 확인해줘."
        assertEquals("", HallucinationFilter.clean("서버 로그를 먼저 확인해줘.", DEFAULT_PROMPT_EXAMPLE, previousText = prev))
    }

    @Test fun dropsTrailingPreviousTextEchoSentenceButKeepsRealSpeech() {
        val prev = "어제 배포한 서버 로그를 먼저 확인해줘."
        val raw = "에러가 있으면 바로 롤백해줘. 서버 로그를 먼저 확인해줘."
        assertEquals("에러가 있으면 바로 롤백해줘.", HallucinationFilter.clean(raw, DEFAULT_PROMPT_EXAMPLE, previousText = prev))
    }

    @Test fun dropsTrailingPromptEchoSentenceButKeepsRealSpeech() {
        val raw = "로그인 버그 수정해줘. 정리한 다음 Claude Code로 테스트 돌려줘."
        assertEquals("로그인 버그 수정해줘.", clean(raw))
    }

    @Test fun dropsTrailingEchoFollowedByStockSentence() {
        val prev = "배포 파이프라인 상태 점검해줘."
        val raw = "알림 설정도 같이 봐줘. 배포 파이프라인 상태 점검해줘. 시청해주셔서 감사합니다."
        assertEquals("알림 설정도 같이 봐줘.", HallucinationFilter.clean(raw, DEFAULT_PROMPT_EXAMPLE, previousText = prev))
    }

    @Test fun keepsNonTrailingShortPromptOverlapAndShortPreviousText() {
        assertEquals("테스트 돌려줘. 그리고 결과 알려줘.", clean("테스트 돌려줘. 그리고 결과 알려줘."))
        assertEquals(
            "다음 단계 진행해. 확인해줘.",
            HallucinationFilter.clean("다음 단계 진행해. 확인해줘.", previousText = "먼저 확인해줘."),
        )
    }
}
