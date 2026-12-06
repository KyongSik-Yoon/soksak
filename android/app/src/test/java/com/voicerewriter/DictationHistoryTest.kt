package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DictationHistoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun entry(
        id: String,
        ts: Long = 1_700_000_000_000L,
        pkg: String = "com.example.app",
        app: String = "Example",
        before: String = "원본 텍스트",
        after: String = "원본 텍스트",
    ) = DictationEntry(
        id = id,
        timestamp = ts,
        appPackage = pkg,
        appLabel = app,
        durationSec = 4,
        words = after.trim().split(Regex("\\s+")).count { it.isNotBlank() },
        accepted = before == after,
        onDevice = true,
        before = before,
        after = after,
    )

    @Test
    fun `JSONL 저장과 복원이 최신순으로 유지된다`() {
        val file = File(tempFolder.root, "dictation_history.jsonl")
        val first = entry("e1", ts = 1000L, after = "첫 번째 기록")
        val second = entry("e2", ts = 2000L, pkg = "com.kakao.talk", app = "KakaoTalk", before = "클로드 코드", after = "Claude Code")

        DictationHistory.recordToFile(file, first)
        DictationHistory.recordToFile(file, second)

        val loaded = DictationHistory.readAllFromFile(file)
        assertEquals(listOf(second, first), loaded)
    }

    @Test
    fun `손상된 JSONL 줄이 섞여 있어도 나머지 기록을 복구한다`() {
        val file = File(tempFolder.root, "dictation_history.jsonl")
        val e1 = entry("e1", after = "정상 첫 줄")
        val e2 = entry("e2", after = "정상 둘째 줄")
        file.writeText(
            listOf(
                e1.toJson().toString(),
                "{broken json line",
                "",
                "not-json-at-all",
                e2.toJson().toString(),
            ).joinToString("\n"),
        )

        val loaded = DictationHistory.readAllFromFile(file)
        assertEquals(listOf(e1, e2), loaded)
    }

    @Test
    fun `MAX_ENTRIES가 500이고 초과 시 오래된 항목부터 잘린다`() {
        assertEquals(500, DictationHistory.MAX_ENTRIES)
        val file = File(tempFolder.root, "dictation_history.jsonl")
        // 505건 작성 후 최신 500건만 남는지 검증
        val seedLines = (504 downTo 1).map { i -> entry("e$i", ts = i.toLong(), after = "문장 $i").toJson().toString() }
        file.writeText(seedLines.joinToString("\n"))

        DictationHistory.recordToFile(file, entry("e505", ts = 505L, after = "문장 505"))

        val loaded = DictationHistory.readAllFromFile(file)
        assertEquals(500, loaded.size)
        assertEquals("e505", loaded.first().id)
        assertEquals("e6", loaded.last().id)
    }

    @Test
    fun `update는 본문과 단어 수를 갱신하고 delete는 대상 항목만 제거한다`() {
        val file = File(tempFolder.root, "dictation_history.jsonl")
        DictationHistory.recordToFile(file, entry("e1", after = "클로드 실행"))
        DictationHistory.recordToFile(file, entry("e2", after = "깃 랩 올려줘"))

        DictationHistory.updateInFile(file, "e2", "GitLab에 MR 올려줘 테스트")

        val afterUpdate = DictationHistory.readAllFromFile(file)
        val updated = afterUpdate.first { it.id == "e2" }
        assertEquals("GitLab에 MR 올려줘 테스트", updated.after)
        assertEquals(4, updated.words)
        assertEquals("클로드 실행", afterUpdate.first { it.id == "e1" }.after)

        DictationHistory.deleteFromFile(file, "e1")
        val afterDelete = DictationHistory.readAllFromFile(file)
        assertEquals(1, afterDelete.size)
        assertEquals("e2", afterDelete.single().id)

        DictationHistory.deleteFromFile(file, "e2")
        assertTrue(DictationHistory.readAllFromFile(file).isEmpty())
    }

    @Test
    fun `인메모리 캐시가 외부 파일 변경과 삭제를 감지해 무효화한다`() {
        val file = File(tempFolder.root, "history-cache.jsonl")
        DictationHistory.recordToFile(file, entry("e1", ts = 1000L, after = "첫 기록"))
        assertEquals(listOf("e1"), DictationHistory.readAllFromFile(file).map { it.id })

        // 외부 프로세스·테스트가 파일을 직접 변경하면 캐시를 버리고 다시 파싱한다.
        val external = entry("ext", ts = 2000L, after = "외부에서 기록된 문장")
        file.writeText(external.toJson().toString())
        file.setLastModified(file.lastModified() + 5_000L)
        assertEquals(listOf("ext"), DictationHistory.readAllFromFile(file).map { it.id })

        // 파일이 삭제되면 빈 목록을 반환한다.
        file.delete()
        assertTrue(DictationHistory.readAllFromFile(file).isEmpty())
    }
}
