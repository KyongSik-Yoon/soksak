package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IsolationWatchTest {
    private val chunk = 512
    private fun IsolationWatch.run(sec: Double, micSound: Boolean, isoSpeech: Boolean) {
        repeat((sec * 16000 / chunk).toInt()) { mic(micSound, chunk); isolated(isoSpeech) }
    }

    @Test fun aVoiceThatComesThroughIsHeard() {
        val w = IsolationWatch()
        w.run(20.0, micSound = true, isoSpeech = true)
        assertFalse(w.unheard)
    }

    @Test fun soundThatIsolationSilencesIsUnheardAfterAWhile() {
        val w = IsolationWatch()
        w.run(8.0, micSound = true, isoSpeech = true)
        w.run(2.0, micSound = true, isoSpeech = false)
        assertFalse(w.unheard) // not yet 2.5s
        w.run(1.0, micSound = true, isoSpeech = false)
        assertTrue(w.unheard)
        // The voice comes back.
        w.run(0.3, micSound = true, isoSpeech = true)
        assertFalse(w.unheard)
    }

    @Test fun aSilentPauseIsNotUnheard() {
        val w = IsolationWatch()
        w.run(8.0, micSound = true, isoSpeech = true)
        w.run(10.0, micSound = false, isoSpeech = false)
        assertFalse(w.unheard)
    }

    @Test fun aTakeThatNeverComesThroughIsUnheardFromTheStart() {
        val w = IsolationWatch()
        w.run(3.0, micSound = true, isoSpeech = false)
        assertTrue(w.unheard)
        assertTrue(w.unheardSeconds > 0.3)
    }

    @Test fun aFewClicksInAPauseAreNotEnoughSound() {
        val w = IsolationWatch()
        repeat(10) { w.run(0.9, micSound = false, isoSpeech = false); w.run(0.1, micSound = true, isoSpeech = false) }
        assertFalse(w.unheard)
    }

    @Test fun scrapsOfTheVoiceLeakingThroughAreNotTheVoiceComingBack() {
        // At home 94% and 97% of two takes were gone and "No voice" never came up: Silero heard
        // a chunk here and there of what leaked through.
        val w = IsolationWatch()
        repeat(10) {
            w.run(0.9, micSound = true, isoSpeech = false)
            w.run(0.1, micSound = true, isoSpeech = true)
        }
        assertTrue(w.unheard)
        assertTrue(w.lostVoice())
    }

    @Test fun aTakeThatCameThroughIsNotLost() {
        val w = IsolationWatch()
        repeat(8) {
            w.run(1.5, micSound = true, isoSpeech = true)
            w.run(0.5, micSound = false, isoSpeech = false)
        }
        assertFalse(w.lostVoice())
        assertEquals(0.0, w.unheardSeconds, 0.0)
    }

    @Test fun aShortTakeIsolationSilencedIsLostBeforeItCouldShowNoVoice() {
        // Too short for the 2.5s "No voice" window, but nothing came through.
        val w = IsolationWatch()
        w.run(2.0, micSound = true, isoSpeech = false)
        assertFalse(w.unheard)
        assertTrue(w.lostVoice())
    }

    @Test fun aWhisperDroppedAfterTenSecondsIsLost() {
        val w = IsolationWatch()
        w.run(10.0, micSound = true, isoSpeech = true)
        w.run(4.0, micSound = true, isoSpeech = false)
        assertTrue(w.lostVoice())
    }

    @Test fun aBlipOfSoundIsNotALostTake() {
        val w = IsolationWatch()
        w.run(0.5, micSound = true, isoSpeech = false)
        w.run(3.0, micSound = false, isoSpeech = false)
        assertFalse(w.lostVoice())
    }

    @Test fun silentSamplesIgnoresShortIsolatedScrapsAfterSpeechDrops() {
        val w = IsolationWatch()
        w.run(10.0, micSound = true, isoSpeech = true)
        assertEquals(0L, w.silentSamples)
        // 분리 출력이 무너지며 0.06s짜리 파편만 간헐적으로 새는 2.2s 구간
        repeat(4) {
            w.run(0.5, micSound = true, isoSpeech = false)
            w.run(0.06, micSound = true, isoSpeech = true)
        }
        assertTrue("파편 누출로 silentSamples가 리셋되면 안 됨", w.silentSamples >= (2.0 * 16000).toLong())
    }

    /** 2026-12-11 폰 로그(3.7s 발화) 재현: 배경 소음 3.6s 중 내 말 0.83s(22%)를 잘 분리한 결과를 버리면 안 된다. */
    @Test fun clearIsolatedSpeechOverLongBackgroundNoiseIsNotLost() {
        val w = IsolationWatch()
        w.run(1.4, micSound = true, isoSpeech = false)
        w.run(0.83, micSound = true, isoSpeech = true)
        w.run(1.4, micSound = true, isoSpeech = false)
        assertFalse("연속 0.5s 이상 정상 분리된 말소리가 있으면 30% 미만이어도 폴백하면 안 됨", w.lostVoice())
    }

    @Test fun briefLeakUnderHalfSecondOverLongNoiseIsStillLost() {
        val w = IsolationWatch()
        w.run(1.5, micSound = true, isoSpeech = false)
        w.run(0.3, micSound = true, isoSpeech = true)
        w.run(1.5, micSound = true, isoSpeech = false)
        assertTrue("0.5s 미만의 짧은 누출만 있고 비율이 30% 미만이면 여전히 원음 폴백해야 함", w.lostVoice())
    }
}
