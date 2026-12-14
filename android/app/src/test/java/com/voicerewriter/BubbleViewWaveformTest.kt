package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleViewWaveformTest {

    @Test
    fun `초기 파형 막대는 QUIET_BAR 이상 0_26 이하의 낮은 정적 패턴을 유지한다`() {
        val bars = BubbleView.INITIAL_BARS
        assertEquals(BubbleView.BAR_COUNT, bars.size)
        for (bar in bars) {
            assertTrue("initial bar $bar must be >= QUIET_BAR (${BubbleView.QUIET_BAR})", bar >= BubbleView.QUIET_BAR)
            assertTrue("initial bar $bar must be <= 0.26f to avoid silence spike", bar <= 0.26f)
        }
        // 완전한 일직선이 아닌 미세한 정적 윤곽을 유지한다.
        assertTrue(bars.toSet().size > 1)
    }
}
