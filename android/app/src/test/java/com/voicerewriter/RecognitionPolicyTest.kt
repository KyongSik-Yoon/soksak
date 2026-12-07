package com.voicerewriter

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionPolicyTest {
    @Test fun theMicrophoneIsOpenedForTheCallerUnlessToldOtherwise() {
        assertTrue(RecognitionPolicy.attributed(null, sameSigner = false, sdk = 36))
        assertTrue(RecognitionPolicy.attributed(RecognitionPolicy.MIC_ATTRIBUTED, sameSigner = true, sdk = 36))
        assertTrue(RecognitionPolicy.attributed("anything else", sameSigner = true, sdk = 36))
    }

    @Test fun onlyAnAppWithOurSignatureMayBorrowSoksaksOwnMicrophone() {
        assertFalse(RecognitionPolicy.attributed(RecognitionPolicy.MIC_PLAIN, sameSigner = true, sdk = 36))
        // A stranger asking for it would hear through Soksak while it could not open the mic itself.
        assertTrue(RecognitionPolicy.attributed(RecognitionPolicy.MIC_PLAIN, sameSigner = false, sdk = 36))
    }

    @Test fun beforeAndroid12ThereIsNoAttribution() {
        assertFalse(RecognitionPolicy.attributed(null, sameSigner = false, sdk = 30))
        assertFalse(RecognitionPolicy.attributed(RecognitionPolicy.MIC_ATTRIBUTED, sameSigner = false, sdk = 30))
    }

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
