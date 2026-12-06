package com.voicerewriter

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VocabRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `다단어 치환을 LCS diff로 학습한다`() {
        assertEquals(
            listOf("깃 랩" to "GitLab"),
            VocabRepository.extractCorrections("깃 랩 올려줘", "GitLab 올려줘"),
        )
        assertEquals(
            listOf("위스퍼 씨피피" to "whisper.cpp"),
            VocabRepository.extractCorrections("위스퍼 씨피피 빌드해줘", "whisper.cpp 빌드해줘"),
        )
        assertEquals(
            listOf("씨 플러스 플러스" to "C++"),
            VocabRepository.extractCorrections("씨 플러스 플러스 코드 봐줘", "C++ 코드 봐줘"),
        )
    }

    @Test
    fun `양쪽 끝에 동일한 한국어 조사가 붙으면 조사를 벗겨 저장한다`() {
        assertEquals(
            listOf("실내로" to "Silero"),
            VocabRepository.extractCorrections("실내로가 너무 민감해", "Silero가 너무 민감해"),
        )
        assertEquals(
            listOf("깃 랩" to "GitLab"),
            VocabRepository.extractCorrections("깃 랩에서 MR 확인해줘", "GitLab에서 MR 확인해줘"),
        )
        assertEquals(
            listOf("위스퍼 씨피피" to "whisper.cpp"),
            VocabRepository.extractCorrections("위스퍼 씨피피로 실행해", "whisper.cpp로 실행해"),
        )
        assertEquals(
            listOf("실내로" to "Silero"),
            VocabRepository.extractCorrections("실내로보다 빠르다", "Silero보다 빠르다"),
        )
    }

    @Test
    fun `과도한 재작성과 숫자 이메일 URL은 학습에서 제외한다`() {
        assertTrue(
            VocabRepository.extractCorrections(
                "어제 회의에서 논의한 내용을 전부 새로 정리해서 공유해 줘",
                "오늘 배포 일정과 체크리스트를 다시 작성해서 보내 줘",
            ).isEmpty(),
        )
        assertTrue(VocabRepository.extractCorrections("포트 8080 열어줘", "포트 9090 열어줘").isEmpty())
        assertTrue(VocabRepository.extractCorrections("메일은 a@b.com 이야", "메일은 c@d.com 이야").isEmpty())
        assertTrue(
            VocabRepository.extractCorrections(
                "링크는 https://old.example.com 참고",
                "링크는 https://new.example.com 참고",
            ).isEmpty(),
        )
    }

    @Test
    fun `learnFromEditDetailed와 learnFromEdit이 파일에 저장하고 컨텍스트 프롬프트를 생성한다`() = runBlocking {
        val repo = VocabRepository(File(tempFolder.root, "vocab.json"))
        val learned = repo.learnFromEditDetailed(
            "실내로가 동작하고 위스퍼 씨피피로 전사해",
            "Silero가 동작하고 whisper.cpp로 전사해",
        )
        assertEquals(listOf("실내로" to "Silero", "위스퍼 씨피피" to "whisper.cpp"), learned)

        val count = repo.learnFromEdit("깃 랩에 올려줘", "GitLab에 올려줘")
        assertEquals(1, count)

        val entries = repo.get()
        assertEquals(setOf("Silero", "whisper.cpp", "GitLab"), entries.map { it.canonical }.toSet())
        assertEquals(listOf("실내로"), entries.first { it.canonical == "Silero" }.learnedAliases)
        assertEquals(listOf("위스퍼 씨피피"), entries.first { it.canonical == "whisper.cpp" }.learnedAliases)
        assertEquals(listOf("깃 랩"), entries.first { it.canonical == "GitLab" }.learnedAliases)

        // 연락처 추가 후 앱 컨텍스트별 바이어스 프롬프트 우선순위 확인
        repo.learnAlias("민준이", "김민준", source = "contact")
        val codePrompt = repo.biasPromptForPackage("com.termux", maxChars = 48)
        assertTrue(codePrompt.contains("whisper.cpp"))
        assertTrue(codePrompt.contains("GitLab"))
        val chatPrompt = repo.biasPromptForPackage("com.kakao.talk", maxChars = 20)
        assertEquals("Glossary: 김민준.", chatPrompt)
    }

    @Test
    fun `인메모리 캐시가 write-through로 갱신되고 외부 파일 변경·삭제 시 자동 무효화된다`() = runBlocking {
        val file = File(tempFolder.root, "vocab-cache.json")
        val repoA = VocabRepository(file)
        val repoB = VocabRepository(file)

        // 일괄 학습 1회 저장 후 다른 인스턴스에서도 최신 캐시를 즉시 읽는다.
        val added = repoA.learnAliases(listOf("클로드코드" to "Claude Code", "깃랩" to "GitLab"))
        assertEquals(2, added)
        assertEquals(setOf("Claude Code", "GitLab"), repoB.get().map { it.canonical }.toSet())

        // 외부에서 파일을 직접 덮어쓰면 length/lastModified 변경으로 캐시가 무효화된다.
        file.writeText("""[{"canonical":"Kubernetes","aliases":["쿠버네티스"],"source":"manual"}]""")
        file.setLastModified(file.lastModified() + 5_000L)
        val reloaded = repoA.get()
        assertEquals(1, reloaded.size)
        assertEquals("Kubernetes", reloaded.single().canonical)

        // 파일 삭제 시 빈 목록을 반환한다.
        repoB.clear()
        assertTrue(repoA.get().isEmpty())
    }
}
