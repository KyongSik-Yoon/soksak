package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/**
 * 홈 화면 상태 배지·오늘 집계·앱 필터 정리 헬퍼 검증.
 */
class HomeActivityTest {

    private fun sampleEntry(id: String, ts: Long, appLabel: String) = DictationEntry(
        id = id,
        timestamp = ts,
        appPackage = "pkg.$id",
        appLabel = appLabel,
        durationSec = 3,
        words = 5,
        accepted = true,
        onDevice = true,
        before = "hello",
        after = "hello",
    )

    @Test
    fun `런타임 상태 배지는 설정필요 모델없음 버블꺼짐 준비됨 우선순위로 결정한다`() {
        assertEquals(
            HomeStatusKind.SETUP_NEEDED,
            resolveHomeStatus(micGranted = false, a11yStuck = false, hasReadyModel = false, bubbleOn = false),
        )
        assertEquals(
            HomeStatusKind.SETUP_NEEDED,
            resolveHomeStatus(micGranted = true, a11yStuck = true, hasReadyModel = true, bubbleOn = true),
        )
        assertEquals(
            HomeStatusKind.MODEL_MISSING,
            resolveHomeStatus(micGranted = true, a11yStuck = false, hasReadyModel = false, bubbleOn = false),
        )
        assertEquals(
            HomeStatusKind.BUBBLE_OFF,
            resolveHomeStatus(micGranted = true, a11yStuck = false, hasReadyModel = true, bubbleOn = false),
        )
        assertEquals(
            HomeStatusKind.READY,
            resolveHomeStatus(micGranted = true, a11yStuck = false, hasReadyModel = true, bubbleOn = true),
        )
    }

    @Test
    fun `오늘 받아쓰기 횟수는 로컬 자정 이후 기록만 집계한다`() {
        val noonToday = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 6, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val morningToday = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 6, 0, 1, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val lateYesterday = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 5, 23, 59, 59)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val entries = listOf(
            sampleEntry("1", noonToday, "Chrome"),
            sampleEntry("2", morningToday, "Slack"),
            sampleEntry("3", lateYesterday, "Chrome"),
        )
        assertEquals(2, countTodayEntries(entries, nowMs = noonToday))
    }

    @Test
    fun `원시 패키지명과 긴 시스템 앱 이름을 짧은 표시 라벨로 정리한다`() {
        assertEquals("Google", compactAppLabel("Googlequicksearchbox"))
        assertEquals("Google", compactAppLabel("com.google.android.googlequicksearchbox"))
        assertEquals("Chrome", compactAppLabel("com.android.chrome"))
        assertEquals("KakaoTalk", compactAppLabel("com.kakao.talk"))
        assertEquals("Notes", compactAppLabel("com.example.notes"))
        assertEquals("카카오톡", compactAppLabel("카카오톡"))
    }

    @Test
    fun `앱 필터는 기록 빈도 내림차순 동률이면 최근 사용순으로 정렬하며 원본 키를 유지한다`() {
        val entries = listOf(
            sampleEntry("1", 500L, "Slack"),
            sampleEntry("2", 400L, "Googlequicksearchbox"),
            sampleEntry("3", 300L, "Chrome"),
            sampleEntry("4", 200L, "Googlequicksearchbox"),
            sampleEntry("5", 100L, "Chrome"),
            sampleEntry("6", 50L, "Chrome"),
        )
        val filters = buildHomeAppFilters(entries)
        assertEquals(
            listOf(
                HomeAppFilter(raw = "Chrome", display = "Chrome"),
                HomeAppFilter(raw = "Googlequicksearchbox", display = "Google"),
                HomeAppFilter(raw = "Slack", display = "Slack"),
            ),
            filters,
        )
    }

    @Test
    fun `날짜 그룹 라벨은 연도 경계에서도 오늘·어제·요일·날짜를 정확히 분류한다`() {
        val prevMode = I18n.mode
        I18n.mode = "en"
        try {
            val jan1Noon = Calendar.getInstance().apply {
                set(2027, Calendar.JANUARY, 1, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val dec31Late = Calendar.getInstance().apply {
                set(2026, Calendar.DECEMBER, 31, 23, 55, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val dec29Noon = Calendar.getInstance().apply {
                set(2026, Calendar.DECEMBER, 29, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val dec20Noon = Calendar.getInstance().apply {
                set(2026, Calendar.DECEMBER, 20, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

            assertEquals("Today", formatHomeDayLabel(jan1Noon, nowMs = jan1Noon))
            assertEquals("Yesterday", formatHomeDayLabel(dec31Late, nowMs = jan1Noon))
            assertEquals("Tuesday", formatHomeDayLabel(dec29Noon, nowMs = jan1Noon))
            assertEquals("Sunday · Dec 20", formatHomeDayLabel(dec20Noon, nowMs = jan1Noon))
        } finally {
            I18n.mode = prevMode
        }
    }

    @Test
    fun `절약 시간은 100시간 이상에서 소수 첫째 자리를 생략해 셀 폭을 지킨다`() {
        val prevMode = I18n.mode
        try {
            I18n.mode = "ko"
            assertEquals("10.1시간", formatHomeSavedTime(606.0))
            assertEquals("99.9시간", formatHomeSavedTime(99.9 * 60.0))
            assertEquals("100시간", formatHomeSavedTime(99.96 * 60.0))
            assertEquals("125시간", formatHomeSavedTime(125.4 * 60.0))

            I18n.mode = "en"
            assertEquals("10.1h", formatHomeSavedTime(606.0))
            assertEquals("100h", formatHomeSavedTime(99.96 * 60.0))
        } finally {
            I18n.mode = prevMode
        }
    }

    @Test
    fun `통계 값 분리 헬퍼는 숫자 뒤 한글 단위만 분리하고 영문·단독 문자열은 유지한다`() {
        assertEquals("10.1" to "시간", splitStatValue("10.1시간"))
        assertEquals("12" to "분", splitStatValue("12분"))
        assertEquals("100" to "시간", splitStatValue("100시간"))
        assertEquals("10.1h" to "", splitStatValue("10.1h"))
        assertEquals("32.9K" to "", splitStatValue("32.9K"))
        assertEquals("2" to "", splitStatValue("2"))
        assertEquals("시간" to "", splitStatValue("시간"))
    }
}
