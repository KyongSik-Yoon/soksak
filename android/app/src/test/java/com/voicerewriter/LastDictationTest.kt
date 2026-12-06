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
}
