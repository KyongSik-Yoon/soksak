package com.voicerewriter.textproc

import org.junit.Assert.assertEquals
import org.junit.Test

class KoreanVocabTest {

    private val vocab = listOf(
        VocabEntry("worktree", aliases = listOf("워크트리")),
        VocabEntry("commit", aliases = listOf("커밋")),
        VocabEntry("merge request", aliases = listOf("머지 리퀘스트")),
    )

    private fun fix(s: String) = VocabCorrector.correct(s, vocab)

    @Test
    fun bareAliasIsReplaced() {
        assertEquals("worktree 정리해줘", fix("워크트리 정리해줘"))
    }

    @Test
    fun particleIsKept() {
        assertEquals("worktree를 만들고 worktree에서 작업해", fix("워크트리를 만들고 워크트리에서 작업해"))
    }

    @Test
    fun particleOnLatinTermIsKept() {
        // "README에" was one token, fuzzy-matched to "README" with the particle as the typo.
        val v = listOf(VocabEntry("README", aliases = listOf("리드미")), VocabEntry("Gemini", aliases = listOf("제미니")))
        assertEquals("README에 설치 방법", VocabCorrector.correct("README에 설치 방법", v))
        assertEquals("Gemini에는 없어", VocabCorrector.correct("Gemini에는 없어", v))
        assertEquals("README에 적어", VocabCorrector.correct("리드미에 적어", v))
    }

    @Test
    fun hadaEndingIsKept() {
        assertEquals("commit해줘", fix("커밋해줘"))
    }

    @Test
    fun multiTokenAliasWithParticle() {
        assertEquals("merge request를 올려", fix("머지 리퀘스트를 올려"))
    }

    @Test
    fun unrelatedSuffixIsLeftAlone() {
        // "스" is not a particle, so this is a different word, not "워크트리" + particle.
        assertEquals("워크트리스", fix("워크트리스"))
    }

    @Test
    fun sameLengthKoreanWordsAreNotFuzzyMatched() {
        val v = listOf(VocabEntry("Jennifer", aliases = listOf("제니퍼스")))
        assertEquals("제니퍼다", VocabCorrector.correct("제니퍼다", v))
    }

    @Test
    fun specialCharDevTermsAndPunctuationBoundariesMatch() {
        val v = listOf(
            VocabEntry("Next.js"),
            VocabEntry("whisper.cpp"),
            VocabEntry("C++"),
            VocabEntry("CI/CD"),
            VocabEntry("gpt-4o"),
            VocabEntry("k8s-prod"),
        )
        assertEquals("Next.js로 만들고 whisper.cpp에서 돌려.", VocabCorrector.correct("next.js로 만들고 WHISPER.CPP에서 돌려.", v))
        assertEquals("C++과 CI/CD, (gpt-4o), k8s-prod를 확인해.", VocabCorrector.correct("c++과 ci/cd, (GPT-4O), K8S-PROD를 확인해.", v))
    }

    @Test
    fun mixedKoreanEnglishAliasMatches() {
        val v = listOf(VocabEntry("Claude Code", aliases = listOf("클로드Code")))
        assertEquals("Claude Code로 테스트 돌려줘", VocabCorrector.correct("클로드Code로 테스트 돌려줘", v))
        assertEquals("Claude Code 확인", VocabCorrector.correct("클로드 Code 확인", v))
    }

    @Test
    fun hangulJamoFuzzyMatchesClosePronunciation() {
        val v = listOf(VocabEntry("Silero", aliases = listOf("실내로")))
        assertEquals(1, VocabCorrector.jamoEditDistance("실내로", "실레로"))
        assertEquals("Silero 설정 바꿔줘", VocabCorrector.correct("실레로 설정 바꿔줘", v))
        assertEquals("Silero가 너무 민감해", VocabCorrector.correct("실레로가 너무 민감해", v))
    }

    @Test
    fun shortOneOrTwoSyllableHangulIsNotFuzzyMatched() {
        val v = listOf(
            VocabEntry("Nail", aliases = listOf("네일")),
            VocabEntry("Commit", aliases = listOf("커밋")),
            VocabEntry("Ga", aliases = listOf("가")),
        )
        assertEquals("내일 커민 나", VocabCorrector.correct("내일 커민 나", v))
    }

    @Test
    fun bareContactWithoutAliasIsNeverFuzzyMatchedOnVowelMerge() {
        val v = listOf(VocabEntry("실내로", source = "contact"))
        assertEquals("실네로", VocabCorrector.correct("실네로", v))
    }

    @Test
    fun appContextPrioritizesVocabWithinPromptBudget() {
        val entries = listOf(
            VocabEntry("김철수", source = "contact"),
            VocabEntry("이영희", source = "contact"),
            VocabEntry("whisper.cpp", source = "manual"),
            VocabEntry("k8s-prod", source = "manual"),
            VocabEntry("Next.js", source = "manual"),
        )
        val codeOrder = AppContext.prioritizeForContext(entries, "com.termux").map { it.canonical }
        assertEquals(listOf("whisper.cpp", "k8s-prod", "Next.js"), codeOrder.take(3))

        val chatOrder = AppContext.prioritizeForContext(entries, "com.kakao.talk").map { it.canonical }
        assertEquals(listOf("김철수", "이영희"), chatOrder.take(2))

        val mailOrder = AppContext.prioritizeForContext(entries, "com.google.android.gm").map { it.canonical }
        assertEquals(listOf("김철수", "이영희"), mailOrder.take(2))

        val codePrompt = VocabCorrector.biasPrompt(entries, maxChars = 42, packageName = "com.microsoft.vscode")
        assertEquals("Glossary: whisper.cpp, k8s-prod, Next.js.", codePrompt)

        val chatPrompt = VocabCorrector.biasPrompt(entries, maxChars = 25, packageName = "com.kakao.talk")
        assertEquals("Glossary: 김철수, 이영희.", chatPrompt)
    }

    @Test
    fun compiledIndexCacheReusesAndUpdatesOnVocabChange() {
        val v1 = listOf(
            VocabEntry("Kubernetes", aliases = listOf("쿠버네티스")),
            VocabEntry("ClickHouse", source = "contact"),
            VocabEntry("my email", expansion = "sam@example.com"),
        )
        assertEquals("Kubernetes에서 ClickHouse 쓰고 sam@example.com 보내", VocabCorrector.correct("쿠버네티스에서 clickhouse 쓰고 my email 보내", v1))
        // 동일 단어장으로 재호출 시 캐시된 인덱스로 동일한 결과를 낸다.
        assertEquals("Kubernetes한테 물어봐", VocabCorrector.correct("쿠버네티스한테 물어봐", v1))

        // 단어장이 바뀌면 즉시 새 인덱스로 교정한다.
        val v2 = v1 + VocabEntry("Soksak", aliases = listOf("속삭"))
        assertEquals("Soksak으로 테스트해", VocabCorrector.correct("속삭으로 테스트해", v2))

        // guardRomanizedHindi 가드가 단일 비고유명사·힌디 기능어를 계속 보호한다.
        val hindiVocab = listOf(
            VocabEntry("mean", aliases = listOf("mani")),
            VocabEntry("Srushti", aliases = listOf("srshti")),
        )
        assertEquals("mani Srushti", VocabCorrector.correct("mani srshti", hindiVocab, guardRomanizedHindi = true))
    }
}
