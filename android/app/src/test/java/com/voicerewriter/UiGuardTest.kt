package com.voicerewriter

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules of the screen code that a reader of one file cannot see being broken, checked over the
 * whole main source tree (the way I18nTest checks every tr() key). Each came out of looking at
 * the running app, 2026-12-10: the mistake compiles, and only shows on a Korean or dark screen.
 */
class UiGuardTest {
    private val root: File = listOf(
        File("src/main/java/com/voicerewriter"),
        File("app/src/main/java/com/voicerewriter"),
        File("android/app/src/main/java/com/voicerewriter"),
    ).firstOrNull { it.isDirectory } ?: error("main source dir not found from ${File(".").absolutePath}")

    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    private fun File.codeLines() = readLines().mapIndexed { i, l -> i + 1 to l }
        .filter { (_, l) -> !l.trimStart().startsWith("//") && !l.trimStart().startsWith("*") }

    /**
     * The status greens and reds live in ui/Theme.kt with a light and a dark value each. Written
     * into a screen as a literal they are the light value in both themes: a bright mint box and
     * dark brick text on a dark page.
     */
    @Test fun `status colours are read from the theme, not written into screens`() {
        val statusHex = listOf("3E8E5A", "2E6F4E", "E7F3EA", "DCEFE2", "BFE0C9", "B4502E", "FDE8E2", "FBEAE2", "E9C3B2")
            .map { Regex("0xFF$it", RegexOption.IGNORE_CASE) }
        val hits = sources().filter { it.name != "Theme.kt" }.flatMap { f ->
            f.codeLines().filter { (_, l) -> statusHex.any { it.containsMatchIn(l) } }.map { (n, _) -> "${f.name}:$n" }
        }
        assertTrue("use statusColors() instead of a literal status colour: $hits", hits.isEmpty())
    }

    /**
     * MonoEyebrow carries 0.18em tracking for Latin caps. On Hangul that reads "버 블": every use
     * goes through trackedFor(text), which drops it when the text has Hangul.
     */
    @Test fun `the mono eyebrow style is never used without trackedFor`() {
        val bare = Regex("""style\s*=\s*MonoEyebrow\b(?!\s*\.\s*trackedFor)""")
        val hits = sources().filter { it.name != "Type.kt" }.flatMap { f ->
            f.codeLines().filter { (_, l) -> bare.containsMatchIn(l) }.map { (n, _) -> "${f.name}:$n" }
        }
        assertTrue("MonoEyebrow without .trackedFor(text): $hits", hits.isEmpty())
    }

    /**
     * The XML theme leaves the system bar icons white. A screen that draws its own light surface
     * under the status bar has to call enableEdgeToEdge, or the clock and battery vanish on it
     * (the fix-a-word panel, 2026-12-10). RewriteActivity is a bottom sheet: the status bar stays
     * over the dimmed app behind it, where white icons are right.
     */
    @Test fun `every screen that draws its own content sets the system bar style`() {
        val sheets = setOf("RewriteActivity.kt")
        val hits = sources().filter { it.name !in sheets }.filter { f ->
            val text = f.readText()
            Regex(""":\s*ComponentActivity\(\)""").containsMatchIn(text) &&
                Regex("""\bsetContent\s*\{""").containsMatchIn(text) &&
                !text.contains("enableEdgeToEdge(")
        }.map { it.name }
        assertTrue("activity with setContent but no enableEdgeToEdge(): $hits", hits.isEmpty())
    }

    /**
     * 반투명 플로팅 액티비티에 taskAffinity=""가 빠지면 기본 앱 어피니티를 공유해,
     * 백그라운드에 살아 있던 HomeActivity 태스크까지 포그라운드로 끌어올린다.
     */
    @Test fun `반투명 플로팅 액티비티는 메인 앱 태스크를 끌어올리지 않도록 taskAffinity를 비워야 한다`() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
            File("android/app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile } ?: error("AndroidManifest.xml not found from ${File(".").absolutePath}")
        val manifest = manifestFile.readText()
        val activities = Regex("""<activity\b(.*?)(/>|</activity>)""", RegexOption.DOT_MATCHES_ALL)
            .findAll(manifest).map { it.groupValues[1] }.toList()
        val missing = activities.filter { attrs ->
            "Theme.Soksak.Translucent" in attrs && !Regex("""android:taskAffinity\s*=\s*""""").containsMatchIn(attrs)
        }.map { attrs ->
            Regex("""android:name="([^"]+)"""").find(attrs)?.groupValues?.get(1) ?: attrs.trim()
        }
        assertTrue("Translucent 액티비티에 android:taskAffinity=\"\" 누락: $missing", missing.isEmpty())
    }
}
