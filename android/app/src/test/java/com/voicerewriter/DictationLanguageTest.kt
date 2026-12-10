package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The language list is generated from whisper.cpp's own `g_lang` table, so these tests are
 * really about the coercion boundary: a stored preference is untrusted input, and a code the
 * vendored decoder doesn't know would make `whisper_full` fail at dictation time rather than
 * at the point the bad value was introduced.
 */
class DictationLanguageTest {

    @Test fun `hindi is offered, which is the whole point`() {
        val hi = DictationLanguage.ALL.firstOrNull { it.code == "hi" }
        assertEquals("Hindi", hi?.label)
    }

    @Test fun `english is first, because it is the default and the common case`() {
        assertEquals("en", DictationLanguage.ALL.first().code)
    }

    @Test fun `the major indic languages are all reachable`() {
        // The reason this feature exists. Whisper ships them; we were just never asking.
        val codes = DictationLanguage.ALL.map { it.code }.toSet()
        for (c in listOf("hi", "bn", "ta", "te", "mr", "gu", "kn", "ml", "pa", "ur", "ne")) {
            assertTrue("missing $c", codes.contains(c))
        }
    }

    @Test fun `codes are unique`() {
        val codes = DictationLanguage.ALL.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test fun `an unknown or empty stored value falls back to english`() {
        for (bad in listOf("", "  ", "klingon", "xx", "en-GB")) {
            assertEquals("en", DictationLanguage.normalize(bad))
        }
        assertEquals("en", DictationLanguage.normalize(null))
    }

    @Test fun `normalize accepts case and whitespace from an older write`() {
        assertEquals("hi", DictationLanguage.normalize(" HI "))
    }

    @Test fun `isEnglish treats only english and unknown values as english`() {
        assertTrue(DictationLanguage.isEnglish("en"))
        assertTrue("an unknown value normalizes to english", DictationLanguage.isEnglish("nonsense"))
        assertFalse(DictationLanguage.isEnglish("hi"))
    }

    @Test fun `every offered label is non-blank`() {
        assertTrue(DictationLanguage.ALL.all { it.label.isNotBlank() })
    }

    @Test fun `a fresh install dictates in the phone language when whisper knows it`() {
        // The first thing onboarding asks a Korean user to do is read a Korean sentence aloud.
        assertEquals("ko", DictationLanguage.forDevice(java.util.Locale.KOREA))
        assertEquals("ja", DictationLanguage.forDevice(java.util.Locale.JAPAN))
        assertEquals("en", DictationLanguage.forDevice(java.util.Locale.US))
        assertEquals("en", DictationLanguage.forDevice(java.util.Locale.UK))
    }

    @Test fun `a phone language whisper does not know falls back to english`() {
        assertEquals("en", DictationLanguage.forDevice(java.util.Locale.forLanguageTag("xx")))
        assertEquals("en", DictationLanguage.forDevice(java.util.Locale.ROOT))
    }

    @Test fun `old java language codes still reach their whisper language`() {
        // Locale reports Hebrew as iw and Indonesian as in on older runtimes.
        assertEquals("he", DictationLanguage.forDevice(java.util.Locale.forLanguageTag("he")))
        assertEquals("id", DictationLanguage.forDevice(java.util.Locale.forLanguageTag("id")))
        assertEquals("no", DictationLanguage.forDevice(java.util.Locale.forLanguageTag("nb")))
    }

    @Test fun `a korean screen names the languages in korean`() {
        assertEquals("한국어", DictationLanguage.displayLabel("ko", korean = true))
        assertEquals("영어", DictationLanguage.displayLabel("en", korean = true))
        assertEquals("Korean", DictationLanguage.displayLabel("ko", korean = false))
        // Never blank and never a bare code, whatever the runtime knows about the language.
        for (lang in DictationLanguage.ALL) {
            val name = DictationLanguage.displayLabel(lang.code, korean = true)
            assertTrue("name for ${lang.code}", name.isNotBlank() && !name.equals(lang.code, ignoreCase = true))
        }
    }

    @Test fun `the picker keeps english first and loses no language`() {
        val listed = DictationLanguage.listed(korean = true)
        assertEquals("en", listed.first().code)
        assertEquals(DictationLanguage.ALL.map { it.code }.toSet(), listed.map { it.code }.toSet())
        assertEquals(DictationLanguage.ALL, DictationLanguage.listed(korean = false))
    }
}
