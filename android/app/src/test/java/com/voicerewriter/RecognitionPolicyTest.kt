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

    @Test fun `내장 마이크는 700ms 블루투스 외부 마이크는 2500ms 무음 유예를 사용한다`() {
        assertEquals(700L, RecognitionPolicy.silentProbeMs(externalOrBluetoothMic = false))
        assertEquals(2_500L, RecognitionPolicy.silentProbeMs(externalOrBluetoothMic = true))
    }
}
