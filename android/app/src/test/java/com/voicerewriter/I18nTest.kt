package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class I18nTest {
    /** A Korean template must take exactly the arguments its English key does. */
    @Test fun placeholdersMatch() {
        for ((en, ko) in I18n.KO) {
            assertEquals("placeholders in '$en'", en.split("%s").size, ko.split("%s").size)
        }
    }

    /** Page titles reach tr() through the enum, so a missing entry would not show up in a grep. */
    @Test fun everySettingsPageHasKorean() {
        for (p in SettingsPage.values()) assertEquals("Korean for '${p.title}'", true, I18n.KO.containsKey(p.title))
    }

    @Test fun modeSwitchesLanguage() {
        val before = I18n.mode
        try {
            I18n.mode = "ko"; assertEquals("설정", tr("Settings"))
            assertEquals("빌드 7 업데이트가 있어요.", trf("Build %s is available.", 7))
            I18n.mode = "en"; assertEquals("Settings", tr("Settings"))
            assertEquals("Not in the table", tr("Not in the table"))
        } finally { I18n.mode = before }
    }

    @Test fun homeAndBottomBarHaveKorean() {
        val keys = listOf(
            "Soksak", "Ready", "Home", "Talk", "Settings",
            "Words", "Saved", "Streak", "Accept", "On-device", "on-device",
            "Recent", "Today", "Yesterday", "%s words",
            "Edit", "Copy", "Teach", "Delete", "Before", "After",
            "Unfinished", "Show fewer", "See all %s", "Retry",
            "History is off", "No history yet",
        )
        for (k in keys) assertTrue("Korean for '$k'", I18n.KO.containsKey(k))
    }

    @Test fun homeDateAndTimeFollowI18nMode() {
        val before = I18n.mode
        try {
            val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3, 19, 11, 0) }.timeInMillis
            val yesterday = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 2, 9, 5, 0) }.timeInMillis
            val older = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 20, 14, 30, 0) }.timeInMillis

            I18n.mode = "ko"
            assertEquals("오늘", formatHomeDayLabel(now, now))
            assertEquals("어제", formatHomeDayLabel(yesterday, now))
            assertEquals("11월 20일 · 금요일", formatHomeDayLabel(older, now))
            assertEquals("오후 7:11", formatHomeClockTime(now))

            I18n.mode = "en"
            assertEquals("Today", formatHomeDayLabel(now, now))
            assertEquals("Yesterday", formatHomeDayLabel(yesterday, now))
            assertEquals("Friday · Nov 20", formatHomeDayLabel(older, now))
            assertEquals("7:11 PM", formatHomeClockTime(now))
        } finally { I18n.mode = before }
    }
}
