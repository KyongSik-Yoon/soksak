package com.voicerewriter.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.voicerewriter.R

/**
 * Type system carried over from upstream OpenWispr (handoff): Mulish for UI/wordmark, IBM Plex Mono for the
 * uppercase eyebrow labels. Bundled OFL TTFs in res/font, so it's self-contained.
 */

val Mulish = FontFamily(
    Font(R.font.mulish_medium, FontWeight.Medium),
    Font(R.font.mulish_semibold, FontWeight.SemiBold),
)

val PlexMono = FontFamily(
    Font(R.font.ibm_plex_mono_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
)

/** The "Soksak" wordmark: Mulish 600, tight tracking. */
val Wordmark = TextStyle(
    fontFamily = Mulish,
    fontWeight = FontWeight.SemiBold,
    fontSize = 26.sp,
    letterSpacing = (-0.02).em,
)

/** Mono eyebrow — uppercase state captions / section labels (wide tracking). */
val MonoEyebrow = TextStyle(
    fontFamily = PlexMono,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    letterSpacing = 0.18.em,
)

/**
 * Wide tracking is for Latin caps; Korean (the settings screen is translated) falls back to the system
 * font and the tracking pulls syllables apart ("화 자   게 이 트"). Drop it when the text has Hangul.
 *
 * The mono face goes with it: it has no Hangul, so on such a label it only supplies the space, and
 * a mono space is as wide as a letter ("사용  중", "짧은  말에  맞춤" read as two labels). Mulish
 * gives the ordinary space; Latin-only text keeps the mono look.
 */
fun TextStyle.trackedFor(text: String): TextStyle =
    if (!hasHangul(text)) this
    else copy(letterSpacing = 0.em, fontFamily = if (fontFamily == PlexMono) Mulish else fontFamily)

internal fun hasHangul(text: String): Boolean =
    text.any { it in '가'..'힣' || it in 'ᄀ'..'ᇿ' || it in '㄰'..'㆏' }

private val base = Typography()

/**
 * Korean wraps between words (어절), not between any two syllables: without this a line ends in
 * the middle of a word ("들을 수 있게 해 주 / 세요", "보내지 않 / 아서"). Phrase breaking is honoured
 * from Android 13; older phones keep the platform default. Latin text is unaffected.
 */
private val BodyBreak = LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase)

/** Headings also balance their lines, so a title never leaves one word alone on the last line. */
private val HeadingBreak = LineBreak.Heading

/**
 * [korean] takes the mono caps treatment off the label styles. Material puts the label style on
 * every button, and there the wide tracking pulled Hangul syllables apart ("나 중 에", "업 데 이 트")
 * while the mono font's wide space split the words ("앱  설정  열기") — Hangul itself comes from
 * the system font either way. Same reason as [trackedFor], applied where the text is not ours to
 * wrap.
 */
fun soksakTypography(korean: Boolean): Typography {
    fun label(style: TextStyle, tracking: Double) = style.copy(
        fontFamily = if (korean) Mulish else PlexMono, fontWeight = FontWeight.Medium,
        letterSpacing = if (korean) 0.em else tracking.em, lineBreak = BodyBreak,
    )
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        displayMedium = base.displayMedium.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        displaySmall = base.displaySmall.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        headlineLarge = base.headlineLarge.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        headlineMedium = base.headlineMedium.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        headlineSmall = base.headlineSmall.copy(fontFamily = Mulish, lineBreak = HeadingBreak),
        titleLarge = base.titleLarge.copy(fontFamily = Mulish, fontWeight = FontWeight.SemiBold, lineBreak = BodyBreak),
        titleMedium = base.titleMedium.copy(fontFamily = Mulish, fontWeight = FontWeight.SemiBold, lineBreak = BodyBreak),
        titleSmall = base.titleSmall.copy(fontFamily = Mulish, fontWeight = FontWeight.Medium, lineBreak = BodyBreak),
        bodyLarge = base.bodyLarge.copy(fontFamily = Mulish, lineBreak = BodyBreak),
        bodyMedium = base.bodyMedium.copy(fontFamily = Mulish, lineBreak = BodyBreak),
        bodySmall = base.bodySmall.copy(fontFamily = Mulish, lineBreak = BodyBreak),
        // Uppercase eyebrows (section headers / state captions) → IBM Plex Mono, wide tracking.
        labelLarge = label(base.labelLarge, 0.12),
        labelMedium = label(base.labelMedium, 0.16),
        labelSmall = label(base.labelSmall, 0.16),
    )
}

val SoksakTypography = soksakTypography(korean = false)
val SoksakTypographyKo = soksakTypography(korean = true)
