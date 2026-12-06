package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test fun homeDayLabelHandlesYearBoundary() {
        val before = I18n.mode
        try {
            val jan1 = Calendar.getInstance().apply { set(2027, Calendar.JANUARY, 1, 8, 30, 0) }.timeInMillis
            val dec31 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 31, 23, 45, 0) }.timeInMillis
            val dec29 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 29, 12, 0, 0) }.timeInMillis

            I18n.mode = "ko"
            assertEquals("어제", formatHomeDayLabel(dec31, jan1))
            assertEquals("화요일", formatHomeDayLabel(dec29, jan1))

            I18n.mode = "en"
            assertEquals("Yesterday", formatHomeDayLabel(dec31, jan1))
            assertEquals("Tuesday", formatHomeDayLabel(dec29, jan1))
        } finally { I18n.mode = before }
    }

    @Test fun clearAllDataDialogHasKorean() {
        val keys = listOf(
            "Clear all data?",
            "This permanently deletes your dictation history, stats, saved recordings, personal dictionary, and voice profile on this device. This cannot be undone.",
            "Clear",
            "All on-device data cleared",
        )
        for (k in keys) assertTrue("Korean for '$k'", I18n.KO.containsKey(k))
    }

    @Test fun pcLinkPhase2StringsHaveKorean() {
        val keys = listOf(
            "PC",
            "PC Auto Enter",
            "Presses Enter on the PC after typing. Only works when allow_enter = true is set in soksak-daemon config.",
            "Connected. Typing works, but this computer did not allow Auto Enter (set allow_enter = true in its soksak-daemon config).",
            "Paste pairing link",
            "No soksak://pair link found on clipboard.",
            "Filled from pairing link (%s).",
            "Invalid pairing link.",
            "Paired with %s",
            "Save profile",
            "Save PC profile",
            "Give this computer a short name so you can switch between PCs quickly.",
            "e.g. Work laptop",
            "Saved PCs",
            "PC could not type the text",
            "PC could not press Enter",
            "PC timed out",
            "Text is too long for PC",
            "PC is busy; try again",
            "Too many wrong codes; wait a moment",
            "PC rejected the request",
        )
        for (k in keys) assertTrue("Korean for '$k'", I18n.KO.containsKey(k))
    }

    @Test fun phase3And4StringsHaveKorean() {
        val keys = listOf(
            "Mic busy",
            "Cancelled",
            "Undone",
            "Can't undo",
            "Fix last word",
            "Undo last insert",
            "Soksak bubble",
            "Auto Enter excluded apps",
            "%s excluded",
            "Audio focus while recording",
            "Lower volume",
            "Pause",
            "Prefer Bluetooth or external mic",
            "Live voice test",
            "Similarity %s",
            "Clipping",
            "Input %s dB",
            "Threshold %s",
            "Add room sample",
            "Profile updated (similarity %s).",
            "Search history…",
            "All",
            "Sending to PC…",
            "Learned: '%s' → '%s'",
            "Not your voice",
            "Nothing recognized",
            "Transcription error",
            "Retry with model",
            "Edit word",
            "Search dictionary…",
        )
        for (k in keys) assertTrue("Korean for '$k'", I18n.KO.containsKey(k))
    }

    @Test fun homeSavedTimeFollowsI18nMode() {
        val before = I18n.mode
        try {
            I18n.mode = "ko"
            assertEquals("0분", formatHomeSavedTime(0.0))
            assertEquals("12분", formatHomeSavedTime(12.4))
            assertEquals("1.5시간", formatHomeSavedTime(90.0))

            I18n.mode = "en"
            assertEquals("0m", formatHomeSavedTime(0.0))
            assertEquals("12m", formatHomeSavedTime(12.4))
            assertEquals("1.5h", formatHomeSavedTime(90.0))
        } finally { I18n.mode = before }
    }

    @Test fun voiceEnrollmentActivePhrasesFollowI18nMode() {
        val before = I18n.mode
        try {
            I18n.mode = "ko"
            assertEquals(VoiceEnrollment.PHRASES, VoiceEnrollment.activePhrases())
            I18n.mode = "en"
            assertEquals(VoiceEnrollment.EN_PHRASES, VoiceEnrollment.activePhrases())
            assertEquals(VoiceEnrollment.PHRASES.size, VoiceEnrollment.EN_PHRASES.size)
        } finally { I18n.mode = before }
    }

    /**
     * 정적 전수 키 계약 테스트:
     * main 소스 트리 하위 모든 `.kt` 파일의 `tr("...")`·`trf("...", ...)` 리터럴 키가
     * 단 하나도 빠짐없이 [I18n.KO]에 등록되어 있고 `%s` 자리표시자 수가 일치함을 보장한다.
     */
    @Test fun everyLiteralTrCallInMainSourcesHasKoreanTranslation() {
        val srcRoot = locateMainSourceDir()
        val ktFiles = srcRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "I18n.kt" }
            .sortedBy { it.path }
            .toList()
        assertTrue("No Kotlin source files found under ${srcRoot.absolutePath}", ktFiles.isNotEmpty())

        val missing = mutableListOf<String>()
        val placeholderMismatches = mutableListOf<String>()
        var checkedCalls = 0

        for (file in ktFiles) {
            val relPath = file.relativeTo(srcRoot).path
            for (call in extractLiteralTrCalls(file.readText())) {
                checkedCalls++
                val ko = I18n.KO[call.key]
                if (ko == null) {
                    missing.add("$relPath:${call.line}: ${call.func}(\"${escapeForReport(call.key)}\")")
                } else {
                    if (ko.isBlank()) {
                        missing.add("$relPath:${call.line}: blank Korean value for \"${escapeForReport(call.key)}\"")
                    }
                    val enSlots = call.key.split("%s").size
                    val koSlots = ko.split("%s").size
                    if (enSlots != koSlots) {
                        placeholderMismatches.add(
                            "$relPath:${call.line}: placeholder count mismatch (en=${enSlots - 1}, ko=${koSlots - 1}) for \"${escapeForReport(call.key)}\"",
                        )
                    }
                }
            }
        }

        assertTrue("Expected literal tr/trf calls in main sources", checkedCalls > 0)
        assertTrue(
            "Missing Korean translations in I18n.KO (${missing.size}):\n${missing.joinToString("\n")}",
            missing.isEmpty(),
        )
        assertTrue(
            "Placeholder mismatches in I18n.KO (${placeholderMismatches.size}):\n${placeholderMismatches.joinToString("\n")}",
            placeholderMismatches.isEmpty(),
        )
    }

    private data class LiteralTrCall(val func: String, val key: String, val line: Int)

    private fun locateMainSourceDir(): File {
        val candidates = listOf(
            File("src/main/java/com/voicerewriter"),
            File("app/src/main/java/com/voicerewriter"),
            File("android/app/src/main/java/com/voicerewriter"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate main source dir from ${File(".").absolutePath}")
    }

    /**
     * Kotlin 소스에서 주석·문자열 리터럴(내부 `${...}` 보간 포함)을 안전하게 스캔하며
     * `tr("...")` / `trf("...")` 직접 리터럴 호출 키를 추출한다. 변수 인자(`tr(msg)`)나
     * 보간 문자열(`"$x"`)은 제외한다.
     */
    private fun extractLiteralTrCalls(src: String): List<LiteralTrCall> {
        val out = mutableListOf<LiteralTrCall>()
        val n = src.length
        var i = 0
        var line = 1

        fun advance(to: Int) {
            while (i < to && i < n) {
                if (src[i] == '\n') line++
                i++
            }
        }

        fun scanCode(stopAtClosingBrace: Boolean) {
            var braceDepth = 0
            while (i < n) {
                val c = src[i]
                if (stopAtClosingBrace) {
                    if (c == '{') { braceDepth++; i++; continue }
                    if (c == '}') {
                        if (braceDepth == 0) { i++; return }
                        braceDepth--; i++; continue
                    }
                }
                // 1) 한 줄 주석 건너뛰기
                if (c == '/' && i + 1 < n && src[i + 1] == '/') {
                    advance(i + 2)
                    while (i < n && src[i] != '\n') i++
                    continue
                }
                // 2) 중첩 블록 주석 건너뛰기
                if (c == '/' && i + 1 < n && src[i + 1] == '*') {
                    var depth = 1
                    advance(i + 2)
                    while (i < n && depth > 0) {
                        if (src[i] == '/' && i + 1 < n && src[i + 1] == '*') {
                            depth++; advance(i + 2)
                        } else if (src[i] == '*' && i + 1 < n && src[i + 1] == '/') {
                            depth--; advance(i + 2)
                        } else {
                            if (src[i] == '\n') line++
                            i++
                        }
                    }
                    continue
                }
                // 3) 삼중 따옴표 원시 문자열 건너뛰기 (내부 ${...} 보간은 재귀 스캔)
                if (c == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
                    advance(i + 3)
                    while (i < n) {
                        if (i + 2 < n && src[i] == '"' && src[i + 1] == '"' && src[i + 2] == '"') {
                            advance(i + 3); break
                        }
                        if (src[i] == '$' && i + 1 < n && src[i + 1] == '{') {
                            advance(i + 2)
                            scanCode(stopAtClosingBrace = true)
                            continue
                        }
                        if (src[i] == '\n') line++
                        i++
                    }
                    continue
                }
                // 4) 일반 문자열 리터럴 건너뛰기 (내부 ${...} 보간은 재귀 스캔)
                if (c == '"') {
                    i++
                    while (i < n) {
                        val sc = src[i]
                        if (sc == '"') { i++; break }
                        if (sc == '\\' && i + 1 < n) {
                            if (src[i + 1] == '\n') line++
                            i += 2
                            continue
                        }
                        if (sc == '$' && i + 1 < n && src[i + 1] == '{') {
                            advance(i + 2)
                            scanCode(stopAtClosingBrace = true)
                            continue
                        }
                        if (sc == '\n') line++
                        i++
                    }
                    continue
                }
                // 5) 문자 리터럴 건너뛰기
                if (c == '\'') {
                    i++
                    while (i < n && src[i] != '\'') {
                        if (src[i] == '\\' && i + 1 < n) i += 2 else i++
                    }
                    if (i < n) i++
                    continue
                }
                // 6) 식별자 검사: tr(...) / trf(...)
                if (c.isLetter() || c == '_') {
                    val start = i
                    val startLine = line
                    while (i < n && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    val ident = src.substring(start, i)
                    if ((ident == "tr" || ident == "trf") &&
                        (start == 0 || src[start - 1] != '.')
                    ) {
                        var j = i
                        while (j < n && src[j].isWhitespace()) j++
                        if (j < n && src[j] == '(') {
                            j++
                            while (j < n && src[j].isWhitespace()) j++
                            if (j < n && src[j] == '"' && !(j + 2 < n && src[j + 1] == '"' && src[j + 2] == '"')) {
                                val parsed = parseKotlinStringLiteral(src, j)
                                if (parsed != null) {
                                    // 문자열 리터럴 뒤에 '+' 연결이나 메서드가 붙지 않고 ',' 또는 ')'가 오는 경우만 순수 리터럴 키로 취급
                                    var k = parsed.endIndex
                                    while (k < n && src[k].isWhitespace()) k++
                                    if (k < n && (src[k] == ')' || src[k] == ',')) {
                                        if (!parsed.hasInterpolation) {
                                            out.add(LiteralTrCall(ident, parsed.value, startLine))
                                        }
                                        advance(parsed.endIndex)
                                        continue
                                    }
                                }
                            }
                        }
                    }
                    continue
                }
                if (c == '\n') line++
                i++
            }
        }

        scanCode(stopAtClosingBrace = false)
        return out
    }

    private data class ParsedString(val value: String, val endIndex: Int, val hasInterpolation: Boolean)

    private fun parseKotlinStringLiteral(src: String, openQuoteIdx: Int): ParsedString? {
        val n = src.length
        var i = openQuoteIdx + 1
        val sb = StringBuilder()
        var hasInterpolation = false
        while (i < n) {
            val ch = src[i]
            when (ch) {
                '"' -> return ParsedString(sb.toString(), i + 1, hasInterpolation)
                '\\' -> {
                    if (i + 1 >= n) return null
                    when (val esc = src[i + 1]) {
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'b' -> { sb.append('\b'); i += 2 }
                        '"' -> { sb.append('"'); i += 2 }
                        '\'' -> { sb.append('\''); i += 2 }
                        '\\' -> { sb.append('\\'); i += 2 }
                        '$' -> { sb.append('$'); i += 2 }
                        'u' -> {
                            if (i + 5 >= n) return null
                            val hex = src.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            i += 6
                        }
                        else -> { sb.append(esc); i += 2 }
                    }
                }
                '$' -> {
                    hasInterpolation = true
                    sb.append(ch)
                    i++
                }
                '\n' -> return null
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return null
    }

    private fun escapeForReport(s: String): String =
        s.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"")
}
