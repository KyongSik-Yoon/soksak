package com.voicerewriter.ui

import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.em
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HangulTrackingTest {
    @Test fun detectsHangul() {
        assertTrue(hasHangul("~93MB · 화자 게이트 + 음성 분리"))
        assertTrue(hasHangul("사용 중"))
        assertFalse(hasHangul("~93MB · speaker gate + voice isolation"))
        assertFalse(hasHangul("1.6.0 · build 158"))
    }

    @Test fun dropsTrackingOnlyForHangul() {
        assertEquals(0.em, MonoEyebrow.trackedFor("버블").letterSpacing)
        assertEquals(0.18.em, MonoEyebrow.trackedFor("BUBBLE").letterSpacing)
    }

    /** Material puts the label style on every button: "나 중 에", "앱  설정  열기" on a Korean screen. */
    @Test fun koreanButtonsLoseTheMonoCapsTreatment() {
        for (style in listOf(SoksakTypographyKo.labelLarge, SoksakTypographyKo.labelMedium, SoksakTypographyKo.labelSmall)) {
            assertEquals(0.em, style.letterSpacing)
            assertEquals(Mulish, style.fontFamily)
        }
        assertEquals(0.12.em, SoksakTypography.labelLarge.letterSpacing)
        assertEquals(PlexMono, SoksakTypography.labelLarge.fontFamily)
    }

    /** Korean wraps between words, not between any two syllables ("해 주 / 세요"). */
    @Test fun everyTextStyleBreaksLinesByPhrase() {
        for (t in listOf(SoksakTypography, SoksakTypographyKo)) {
            val styles = listOf(
                t.displayLarge, t.displayMedium, t.displaySmall, t.headlineLarge, t.headlineMedium, t.headlineSmall,
                t.titleLarge, t.titleMedium, t.titleSmall, t.bodyLarge, t.bodyMedium, t.bodySmall,
                t.labelLarge, t.labelMedium, t.labelSmall,
            )
            for (s in styles) assertEquals(LineBreak.WordBreak.Phrase, s.lineBreak.wordBreak)
        }
    }
}
