package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LastDictationTest {

    @Test fun `빈 입력창에 단독 삽입된 텍스트를 되돌리면 빈 문자열과 커서 0이 된다`() {
        assertEquals("" to 0, LastDictation.removeInserted("안녕하세요", "안녕하세요"))
    }

    @Test fun `기존 문장 뒤에 공백과 함께 붙은 직전 삽입 텍스트를 공백까지 제거한다`() {
        assertEquals("앞 문장" to 4, LastDictation.removeInserted("앞 문장 안녕하세요", "안녕하세요"))
    }

    @Test fun `문장 중간에 삽입된 경우 마지막 일치 구간과 앞 공백을 정리한다`() {
        assertEquals("앞 뒤" to 1, LastDictation.removeInserted("앞 안녕 뒤", "안녕"))
        assertEquals("안녕" to 2, LastDictation.removeInserted("안녕 안녕", "안녕"))
    }

    @Test fun `줄바꿈이나 여는 괄호 바로 뒤에 붙은 삽입은 구분자를 보존한다`() {
        assertEquals("첫 줄\n" to 4, LastDictation.removeInserted("첫 줄\n둘째 줄", "둘째 줄"))
        assertEquals("괄호()" to 3, LastDictation.removeInserted("괄호(안녕)", "안녕"))
    }

    @Test fun `문장 맨 앞에 삽입된 경우 뒤따른 단일 공백을 정리한다`() {
        assertEquals("뒤 문장" to 0, LastDictation.removeInserted("안녕 뒤 문장", "안녕"))
    }

    @Test fun `입력창에 대상 텍스트가 없거나 비어 있으면 null을 반환한다`() {
        assertNull(LastDictation.removeInserted("다른 내용", "안녕하세요"))
        assertNull(LastDictation.removeInserted("", "안녕하세요"))
        assertNull(LastDictation.removeInserted("안녕하세요", "   "))
    }

    @Test fun `단어 교정 적용은 문장부호와 공백을 보존한 채 지정된 단어만 치환한다`() {
        val original = "브랜치 머지 후, 디플로이 진행해 줘!"
        val updated = LastDictation.applyWordCorrections(
            original,
            mapOf("머지" to "merge", "디플로이" to "deploy"),
        )
        assertEquals("브랜치 merge 후, deploy 진행해 줘!", updated)
    }

    @Test fun `교정 맵이 비어 있거나 일치하는 단어가 없으면 원문을 그대로 반환한다`() {
        val original = "그대로 유지되는 문장."
        assertEquals(original, LastDictation.applyWordCorrections(original, emptyMap()))
        assertEquals(original, LastDictation.applyWordCorrections(original, mapOf("없는단어" to "other")))
    }

    @Test fun `단어 추출은 특수 기호가 포함된 개발 용어를 하나의 토큰으로 유지한다`() {
        assertEquals(
            listOf("Next.js", "CI/CD", "머지"),
            LastDictation.extractWords("Next.js, CI/CD 머지!"),
        )
    }
}
