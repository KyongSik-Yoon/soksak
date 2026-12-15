package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingWhisperTest {
    private val frame = 320
    private fun frames(sec: Double, v: Float) = List((sec * 16000 / frame).toInt()) { v }

    @Test fun cutsInTheMiddleOfTheFirstLongEnoughPause() {
        // 6s speech, 0.8s pause, 3s speech.
        val e = frames(6.0, 0.1f) + frames(0.8, 0.0f) + frames(3.0, 0.1f)
        val (cut, next) = StreamingWhisper.findCut(e, 0, 0, 0.1f)!!
        val pauseStart = 300 // frames
        // Cut when the pause reaches 0.5s (25 frames), in its middle so far.
        assertEquals((pauseStart + 24 - 25 / 2) * frame, cut)
        assertEquals(pauseStart + 25, next)
    }

    @Test fun noCutBeforeTheMinimumPieceLength() {
        val e = frames(3.0, 0.1f) + frames(0.8, 0.0f) + frames(3.0, 0.1f)
        assertNull(StreamingWhisper.findCut(e, 0, 0, 0.1f))
    }

    @Test fun shortPausesDontCut() {
        val e = frames(6.0, 0.1f) + frames(0.3, 0.0f) + frames(3.0, 0.1f)
        assertNull(StreamingWhisper.findCut(e, 0, 0, 0.1f))
    }

    @Test fun levelIsThe95thPercentile() {
        val e = List(100) { it / 100f }
        assertEquals(0.94f, StreamingWhisper.level(e), 1e-6f)
    }

    @Test fun tailDropsTheAutoStopSilence() {
        // Piece starts at 6s: 2s speech then 3s of auto-stop silence.
        val e = frames(6.0, 0.1f) + frames(2.0, 0.1f) + frames(3.0, 0.001f)
        val start = 6 * 16000
        val end = StreamingWhisper.tailEnd(e, start, e.size * frame, 0.1f)
        assertEquals(8 * 16000 + (StreamingWhisper.TAIL_MARGIN_S * 16000).toInt(), end)
    }

    @Test fun tailWithoutVoiceKeepsEverything() {
        val e = frames(6.0, 0.1f) + frames(2.0, 0.001f)
        assertEquals(e.size * frame, StreamingWhisper.tailEnd(e, 6 * 16000, e.size * frame, 0.1f))
    }

    @Test fun tailNeverRunsPastTheRecording() {
        val e = frames(3.0, 0.1f)
        assertEquals(e.size * frame, StreamingWhisper.tailEnd(e, 0, e.size * frame, 0.1f))
    }

    @Test fun quietModeCutsOnSpeechFlagsAfterALongerPause() {
        // 1 = whisper heard, 0 = not (50 frames a second), as quiet mode fills the list.
        val speech = List(6 * 50) { 1f }
        val shortGap = speech + List(30) { 0f } + List(50) { 1f } // 0.6s: may be a missed whisper
        assertNull(StreamingWhisper.findCut(shortGap, 0, 0, 1f, StreamingWhisper.QUIET_PAUSE_S))
        val pause = speech + List(40) { 0f } + List(50) { 1f } // 0.8s
        val (cut, _) = StreamingWhisper.findCut(pause, 0, 0, 1f, StreamingWhisper.QUIET_PAUSE_S)!!
        assertTrue(cut > 6 * 16000 && cut < (6 * 50 + 40) * 320)
    }

    @Test fun quietModeTakesAShorterPauseOnceThePieceIsLong() {
        fun take(speechS: Int, gapFrames: Int) = List(speechS * 50) { 1f } + List(gapFrames) { 0f } + List(50) { 1f }
        fun cut(e: List<Float>) = StreamingWhisper.findCut(e, 0, 0, 1f, StreamingWhisper.QUIET_PAUSE_S, relax = true)
        assertNull(cut(take(6, 30)))    // 0.6s after 6s: wait for a real pause
        assertNotNull(cut(take(9, 30))) // after 9s, 0.5s will do
        assertNull(cut(take(9, 20)))
        assertNotNull(cut(take(12, 20))) // after 11s, 0.3s
        // Spoken takes are untouched.
        assertNull(StreamingWhisper.findCut(take(12, 20), 0, 0, 1f))
    }

    private fun chunks(sec: Double, v: Boolean) = List((sec * 16000 / 512).toInt()) { v }
    private fun vad(vararg parts: List<Boolean>) = StreamingWhisper.framesFromFlags(parts.toList().flatten().toBooleanArray(), 0)

    @Test fun aNoisyTakeIsCutByTheVadOnceThePieceIsLong() {
        // Pauses only 14 dB under the speech (road noise): 12s speech, 0.4s pause, 3s speech.
        val e = frames(12.0, 0.1f) + frames(0.4, 0.02f) + frames(3.0, 0.1f)
        val lvl = StreamingWhisper.level(e)
        assertNull(StreamingWhisper.findCut(e, 0, 0, lvl))
        val c = StreamingWhisper.pickCut(e, vad(chunks(12.0, true), chunks(0.4, false), chunks(3.0, true)), 0, 0, 0, lvl)!!
        assertTrue(c.byVad)
        assertTrue("cut at ${c.sample}", c.sample in 12 * 16000..(12.4 * 16000).toInt())
        // Without the VAD, as before: no cut.
        assertNull(StreamingWhisper.pickCut(e, null, 0, 0, 0, lvl))
    }

    @Test fun theVadDoesNotCutAPieceShorterThanElevenSeconds() {
        val e = frames(6.0, 0.1f) + frames(0.8, 0.02f) + frames(3.0, 0.1f)
        assertNull(StreamingWhisper.pickCut(e, vad(chunks(6.0, true), chunks(0.8, false), chunks(3.0, true)), 0, 0, 0, StreamingWhisper.level(e)))
    }

    @Test fun aQuietRoomIsCutByLoudnessWhateverTheVadSays() {
        val e = frames(6.0, 0.1f) + frames(0.8, 0.0f) + frames(3.0, 0.1f)
        val lvl = StreamingWhisper.level(e)
        val plain = StreamingWhisper.findCut(e, 0, 0, lvl)!!
        val c = StreamingWhisper.pickCut(e, vad(chunks(9.8, true)), 0, 0, 0, lvl)!!
        assertEquals(plain.first, c.sample)
        assertEquals(plain.second, c.nextFrame)
        assertTrue(!c.byVad)
    }

    @Test fun aPieceIsSkippedOnlyWhenATestThatWorksHearsNothing() {
        val sr = 16000
        val piece = 5 * sr
        // Too little sound: skipped whatever the VAD says.
        assertNotNull(StreamingWhisper.skipReason(sr / 10, null, 0, piece, false))
        // Loud, no VAD: decoded.
        assertNull(StreamingWhisper.skipReason(piece, null, 0, piece, false))
        // Loud, the VAD heard speech earlier in the take but none in this piece (road noise): skipped.
        val flags = BooleanArray(400) { it < 100 } // speech in the first 3.2s only
        assertNotNull(StreamingWhisper.skipReason(piece, flags, 5 * sr, 10 * sr, true))
        assertNull(StreamingWhisper.skipReason(piece, flags, 0, piece, true))
        // One short word (4 chunks, 0.13s) is enough.
        val word = BooleanArray(400) { it < 100 || it in 200..203 }
        assertNull(StreamingWhisper.skipReason(piece, word, 5 * sr, 10 * sr, true))
        // A VAD that is not trusted drops nothing.
        assertNull(StreamingWhisper.skipReason(piece, BooleanArray(400), 0, piece, false))
    }

    @Test fun theVadIsTrustedOnlyIfItHearsAShareOfWhatIsLoud() {
        // build-175: a soft voice, 23.4s with about 60% of it over the loudness test, and the VAD heard one chunk.
        assertTrue(!StreamingWhisper.vadTrusted(voicedFrames = 700, vadSpeechFrames = 2))
        assertTrue(!StreamingWhisper.vadTrusted(voicedFrames = 700, vadSpeechFrames = 0))
        // A car: everything is loud, the VAD hears the 80% that is speech.
        assertTrue(StreamingWhisper.vadTrusted(voicedFrames = 1200, vadSpeechFrames = 960))
        // A quiet room.
        assertTrue(StreamingWhisper.vadTrusted(voicedFrames = 400, vadSpeechFrames = 380))
        assertTrue(!StreamingWhisper.vadTrusted(0, 0))
        // build-176: 20.4s, about a third of it loud, the VAD heard 3% of the take.
        assertTrue(!StreamingWhisper.vadTrusted(voicedFrames = 340, vadSpeechFrames = 31))
    }

    @Test fun findCutToleratesAStartPastTheFramesItHas() {
        assertNull(StreamingWhisper.findCut(frames(1.0, 0f), 0, 500, 1f))
    }

    @Test fun framesFromFlagsGoesByTheChunkUnderEachFramesMiddle() {
        val flags = BooleanArray(8) { it != 3 } // chunk 3 = samples 1536..2047
        val f = StreamingWhisper.framesFromFlags(flags, 0)
        assertEquals(12, f.size) // 4096 samples
        assertEquals(listOf(5), f.indices.filter { f[it] == 0f }) // frame 5's middle is sample 1760
        assertEquals(f.drop(4), StreamingWhisper.framesFromFlags(flags, 4))
    }

    @Test fun pauseStatsCountsByLength() {
        val e = List(50) { 1f } + List(40) { 0f } + List(50) { 1f } + List(12) { 0f } + List(50) { 1f }
        val s = StreamingWhisper.pauseStats(e)
        assertTrue(s, s.contains(">=0.2s:2") && s.contains(">=0.7s:1") && s.contains(">=1.0s:0"))
    }

    @Test fun `조용히 말하기의 짧은 꼬리 조각에서 나온 단독 감사 상투구만 버린다`() {
        val sr = 16000
        // 2026-11-28 폰 로그: 자동 중지 대기(2.2s) 때문에 총 2.77s지만 실제 소리는 0.1~0.3s뿐인 꼬리에서 "감사합니다."
        assertTrue(StreamingWhisper.dropsQuietTailHallucination("감사합니다.", (0.1 * sr).toInt(), isQuietTail = true))
        assertTrue(StreamingWhisper.dropsQuietTailHallucination("감사합니다.", (0.3 * sr).toInt(), isQuietTail = true))
        assertTrue(StreamingWhisper.dropsQuietTailHallucination("고맙습니다.", (0.5 * sr).toInt(), isQuietTail = true))
        // 단독 1조각 녹음(isQuietTail=false)이나 실제 소리가 긴 꼬리는 유지
        assertTrue(!StreamingWhisper.dropsQuietTailHallucination("감사합니다.", (0.3 * sr).toInt(), isQuietTail = false))
        assertTrue(!StreamingWhisper.dropsQuietTailHallucination("감사합니다.", (1.2 * sr).toInt(), isQuietTail = true))
        // 다른 말이 섞인 문장은 건드리지 않음
        assertTrue(!StreamingWhisper.dropsQuietTailHallucination("확인해 주세요. 감사합니다.", (0.3 * sr).toInt(), isQuietTail = true))
    }

    @Test fun `세대 전환 시 구 세대 텍스트와 실패를 즉시 폐기하고 뒤늦은 구 세대 결과를 무시한다`() {
        val buf = StreamingWhisper.GenerationResults()
        assertEquals(0, buf.generation)
        assertTrue(buf.appendText(0, "구세대 조각"))
        assertTrue(buf.recordFailure(0, IllegalStateException("old failure")))
        assertNull(buf.snapshotResult())

        // 원음 전환으로 세대 1 진입 -> 구 세대 텍스트/실패 즉시 폐기
        assertTrue(buf.switchTo(1))
        assertEquals(1, buf.generation)
        assertEquals("", buf.snapshotResult())
        assertTrue(!buf.hasFailure(1))

        // 구 세대(0)에서 실행 중이던 decode 결과나 예외가 뒤늦게 도착해도 무시됨
        assertTrue(!buf.appendText(0, "뒤늦은 구세대 결과"))
        assertTrue(!buf.recordFailure(0, RuntimeException("late old error")))
        assertNull(buf.previousText(0))
        assertEquals("", buf.snapshotResult())

        // 현 세대(1) 텍스트만 정상 누적됨
        assertTrue(buf.appendText(1, "원음 첫 조각"))
        assertEquals("원음 첫 조각", buf.previousText(1))
        assertTrue(buf.appendText(1, "원음 둘째 조각"))
        assertEquals("원음 첫 조각 원음 둘째 조각", buf.snapshotResult())
    }

    @Test fun `EnergyHistogram의 p95와 임계치 초과 카운트가 정렬 기반 level과 일치한다`() {
        // 1) 균일 분포 0.00..0.99
        val uniform = List(100) { it / 100f }
        val h1 = StreamingWhisper.EnergyHistogram()
        for (v in uniform) h1.add(v)
        assertEquals(StreamingWhisper.level(uniform), h1.percentile95(), 1e-3f)

        // 2) 고정 음량 + 무음 혼합(15,000프레임 = 5분 분량)
        val longTake = ArrayList<Float>(15_000)
        val h2 = StreamingWhisper.EnergyHistogram()
        for (i in 0 until 15_000) {
            val v = when {
                i % 10 < 3 -> 0.0002f + (i % 7) * 1e-5f
                i % 10 < 9 -> 0.04f + (i % 50) * 0.002f
                else -> 0.18f + (i % 20) * 0.005f
            }
            longTake.add(v)
            h2.add(v)
        }
        val exactLvl = StreamingWhisper.level(longTake)
        val histLvl = h2.percentile95()
        assertEquals("대용량 분포 p95 오차가 1% 이내여야 함", exactLvl, histLvl, exactLvl * 0.01f)

        val thr = maxOf(exactLvl * 0.1f, 1e-4f)
        val exactVoiced = longTake.count { it > thr }
        val histVoiced = h2.countGreaterThan(thr)
        assertTrue(
            "임계치 초과 프레임 수 차이가 1% 이내여야 함: exact=$exactVoiced hist=$histVoiced",
            kotlin.math.abs(exactVoiced - histVoiced) <= exactVoiced * 0.01 + 2,
        )

        // 3) clear() 후 재사용 시 이전 값이 남지 않음
        h2.clear()
        assertEquals(0f, h2.percentile95(), 1e-6f)
        assertEquals(0, h2.countGreaterThan(1e-4f))
        repeat(20) { h2.add(0.12f) }
        assertEquals(0.12f, h2.percentile95(), 1e-6f)
    }

    @Test fun `skipReasonForSpeechChunks는 전체 배열 복사 없는 청크 수 판정과 동일하게 동작한다`() {
        val sr = 16000
        // VAD 신뢰 가능 + 말소리 청크 충분 + 약한 말꼬리(0.10s > 0)는 살린다.
        assertNull(StreamingWhisper.skipReasonForSpeechChunks(sr / 10, 10, trusted = true))
        // 완전 무음(0 마스킹 등)은 VAD 청크가 있어도 건너뛴다.
        assertNotNull(StreamingWhisper.skipReasonForSpeechChunks(0, 10, trusted = true))
        assertNull(StreamingWhisper.skipReasonForSpeechChunks(sr, null, trusted = true))
        assertNull(StreamingWhisper.skipReasonForSpeechChunks(sr, 0, trusted = false))
        assertNotNull(StreamingWhisper.skipReasonForSpeechChunks(sr / 10, 10, trusted = false))
        assertNotNull(StreamingWhisper.skipReasonForSpeechChunks(sr, 2, trusted = true))
        assertNull(StreamingWhisper.skipReasonForSpeechChunks(sr, 4, trusted = true))
    }

    @Test fun `spokenTailEnd는 VAD가 신뢰될 때 약한 말꼬리를 음량 문턱으로 조기 절단하지 않는다`() {
        val sr = 16000
        // 0..2s 큰 소리, 2..3s 약한 말꼬리(p95*0.1 미만), 3..5s 무음
        val energies = frames(2.0, 0.1f) + frames(1.0, 0.005f) + frames(2.0, 0.0001f)
        val vad = frames(3.0, 1f) + frames(2.0, 0f)
        val rawEnd = energies.size * frame

        // trustVad=true면 VAD 말 끝(3.0s) + TAIL_MARGIN_S까지 보존한다.
        val endTrusted = StreamingWhisper.spokenTailEnd(energies, vad, trustVad = true, pieceStart = 0, rawEnd = rawEnd, lvl = 0.1f)
        assertEquals(3 * sr + (StreamingWhisper.TAIL_MARGIN_S * sr).toInt(), endTrusted)

        // 도로 소음에서 음량이 끝까지 커도 trustVad=true면 VAD 말 끝에서 자른다.
        val noisy = frames(5.0, 0.1f)
        val endNoisy = StreamingWhisper.spokenTailEnd(noisy, vad, trustVad = true, pieceStart = 0, rawEnd = rawEnd, lvl = 0.1f)
        assertEquals(3 * sr + (StreamingWhisper.TAIL_MARGIN_S * sr).toInt(), endNoisy)

        // trustVad=false면 기존처럼 energies 기준을 따른다.
        val endUntrusted = StreamingWhisper.spokenTailEnd(energies, vad, trustVad = false, pieceStart = 0, rawEnd = rawEnd, lvl = 0.1f)
        assertEquals(2 * sr + (StreamingWhisper.TAIL_MARGIN_S * sr).toInt(), endUntrusted)
    }
}
