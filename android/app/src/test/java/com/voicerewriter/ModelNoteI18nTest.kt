package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model table is data, so I18nTest's scan of tr() literals never saw its notes: the model
 * list showed "~264MB · tuned for short clips" on an otherwise Korean screen.
 */
class ModelNoteI18nTest {
    /** A size ("~264MB") or a product name ("Snapdragon NPU") reads the same in both languages. */
    private fun sameInBothLanguages(piece: String) =
        piece.matches(Regex("""~?[\d.]+\s?[KMG]B""")) || piece == "Snapdragon NPU"

    @Test fun `every piece of every model note has korean`() {
        for (model in WhisperModelManager.MODELS) {
            for (piece in model.sizeLabel.split(" · ")) {
                assertTrue(
                    "\"$piece\" in the note of ${model.id} has no entry in I18n.KO",
                    sameInBothLanguages(piece) || piece in I18n.KO,
                )
            }
        }
    }

    @Test fun `a note is translated piece by piece and left alone in english`() {
        val before = I18n.mode
        try {
            I18n.mode = "ko"
            assertEquals("~264MB · 짧은 말에 맞춤", localizedModelNote("~264MB · tuned for short clips"))
            assertEquals("~1.6GB · Snapdragon NPU", localizedModelNote("~1.6GB · Snapdragon NPU"))
            I18n.mode = "en"
            assertEquals("~264MB · tuned for short clips", localizedModelNote("~264MB · tuned for short clips"))
        } finally { I18n.mode = before }
    }
}
