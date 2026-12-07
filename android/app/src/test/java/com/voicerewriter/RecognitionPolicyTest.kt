package com.voicerewriter

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Test

class RecognitionPolicyTest {
    @Test fun speechTheGateRejectedIsNoMatchAndSilenceIsATimeout() {
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, RecognitionPolicy.emptyError(gateRejected = true))
        assertEquals(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, RecognitionPolicy.emptyError(gateRejected = false))
    }

    @Test fun levelsAreDecibelsBelowFullScale() {
        assertEquals(-90f, RecognitionPolicy.rmsDb(0), 0.01f)
        assertEquals(0f, RecognitionPolicy.rmsDb(32767), 0.01f)
        assertEquals(-6.02f, RecognitionPolicy.rmsDb(16384), 0.01f)
        assertEquals(0f, RecognitionPolicy.rmsDb(99999), 0.01f)
    }
}
