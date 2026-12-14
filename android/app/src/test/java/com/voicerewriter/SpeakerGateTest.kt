package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SpeakerGate] 규칙 A·B 마스킹, 저유사도 폴백 및 [SpeakerGateSession] Auto-stop 보호 검증 테스트. */
class SpeakerGateTest {
    private val sr = SpeakerGate.SR
    private val chunk = SpeakerGate.VAD_CHUNK

    private fun makeConstantPcm(samples: Int, amp: Short = 2000): ShortArray = ShortArray(samples) { amp }

    private fun probsForIntervals(totalSamples: Int, vararg intervals: Pair<Int, Int>): FloatArray {
        val frames = totalSamples / chunk
        return FloatArray(frames) { idx ->
            val pos = idx * chunk
            if (intervals.any { pos in it.first until it.second }) 0.85f else 0.05f
        }
    }

    @Test fun `rule A zeroes standalone non-target segment and keeps target segment`() {
        val total = 5 * sr // 5초
        val pcm = makeConstantPcm(total, amp = 3000)
        // 0.3s..1.5s: 내 목소리, 2.5s..4.0s: TV/타인 목소리 (간격 1.0s > 0.3s 이므로 별도 세그먼트)
        val seg1 = (0.3 * sr).toInt() to (1.5 * sr).toInt()
        val seg2 = (2.5 * sr).toInt() to (4.0 * sr).toInt()
        val probs = probsForIntervals(total, seg1, seg2)

        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(2, segs.size)

        val scored = ArrayList<SpeakerGate.ScoredWindow>()
        for (seg in segs) {
            scored += SpeakerGate.scoreSegment(seg.start, seg.end) { start, _ ->
                if (start < 2 * sr) 0.72f else 0.10f
            }
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored)
        assertEquals(1, res.keepRanges.size)
        // 내 목소리 세그먼트 중심부는 원본 진폭 유지
        assertEquals(3000.toShort(), res.samples[(0.9 * sr).toInt()])
        // 타인 세그먼트 중심부는 0으로 마스킹
        assertEquals(0.toShort(), res.samples[(3.2 * sr).toInt()])
    }

    @Test fun `rule B trims only non-target tails of mixed segment and preserves interior`() {
        val total = 5 * sr
        val pcm = makeConstantPcm(total, amp = 2500)
        // 연속된 단일 세그먼트 0.2s..4.5s
        val seg = (0.2 * sr).toInt() to (4.5 * sr).toInt()
        val probs = probsForIntervals(total, seg)
        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(1, segs.size)

        // 앞(0..1.2s): 타인(0.10), 중간(1.2s..2.8s): 1.6s~2.0s 순간 비타겟 창(0.15)이 섞인 내 목소리(0.65), 뒤(2.8s..4.5s): 타인(0.10)
        val scored = SpeakerGate.scoreSegment(segs[0].start, segs[0].end) { start, _ ->
            val sec = start.toFloat() / sr
            when {
                sec < 1.1f -> 0.10f
                sec in 1.55f..1.95f -> 0.15f // 동시 발화/잠깐 끼어든 구간
                sec < 2.6f -> 0.68f
                else -> 0.10f
            }
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored)
        assertEquals(1, res.keepRanges.size)
        // 앞뒤 비타겟 꼬리는 마스킹됨
        assertEquals(0.toShort(), res.samples[(0.4 * sr).toInt()])
        assertEquals(0.toShort(), res.samples[(4.0 * sr).toInt()])
        // 순간 저점(0.15f)이 있던 내부 구간도 통째로 보존됨 (overlap0 보호)
        assertEquals(2500.toShort(), res.samples[(1.8 * sr).toInt()])
    }

    @Test fun `fallback threshold preserves quiet solo segment below 0_35`() {
        val total = 3 * sr
        val pcm = makeConstantPcm(total, amp = 1800)
        val probs = probsForIntervals(total, (0.3 * sr).toInt() to (2.0 * sr).toInt())
        val segs = SpeakerGate.activeSegments(probs, total)
        val scored = SpeakerGate.scoreSegment(segs[0].start, segs[0].end) { _, _ -> 0.29f }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored)
        assertEquals(1, res.keepRanges.size)
        assertEquals(1800.toShort(), res.samples[(1.0 * sr).toInt()])
    }

    @Test fun `take with no target window keeps its speech as rejected with the best score`() {
        val total = 4 * sr
        val pcm = makeConstantPcm(total, amp = 2200)
        val speech = (1.0 * sr).toInt() to (2.5 * sr).toInt()
        val probs = probsForIntervals(total, speech)
        val segs = SpeakerGate.activeSegments(probs, total)
        val scored = SpeakerGate.scoreSegment(segs[0].start, segs[0].end) { start, _ ->
            if (start < (1.2 * sr).toInt()) 0.12f else 0.21f
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored)
        assertTrue("nothing is transcribed", res.samples.isEmpty())
        val rejected = res.rejected!!
        // the speech segment (with its pads) is kept, the silence around it is not
        assertTrue(rejected.size >= speech.second - speech.first)
        assertTrue(rejected.size < total)
        assertEquals(0.21f, res.bestSimilarity, 1e-6f)
        assertEquals(scored.size, res.windows)
    }

    @Test fun `silent take has nothing to reject`() {
        val total = 2 * sr
        val res = SpeakerGate.applyGateMask(makeConstantPcm(total), FloatArray(total / chunk) { 0.05f }, emptyList())
        assertTrue(res.samples.isEmpty())
        assertEquals(null, res.rejected)
    }

    @Test fun `session ignores TV voice for auto-stop and masks settled non-target streaming chunk`() {
        val hangover = 2 * sr // 2초 무음 시 Auto-stop
        val session = SpeakerGateSession(
            scorer = { start, _ ->
                // 0..2.0초는 내 목소리(0.75), 2.5초 이후는 TV 타인 말소리(0.08)
                if (start < 2 * sr) 0.75f else 0.08f
            },
            vadAutoStop = true,
            hangoverSamples = hangover,
        )

        val pcm = makeConstantPcm(7 * sr, amp = 1500)
        var end = 0
        // 1) 0..2.0s 타겟 발화 + 0.85s 쉼 (간격 > 0.60s 이므로 별도 세그먼트로 분리됨)
        while (end < (2.85 * sr).toInt()) {
            val prob = if (end <= 2 * sr) 0.85f else 0.05f
            end += chunk
            assertFalse(session.onVadFrame(prob, end))
        }
        // 백그라운드 스코러가 내 목소리 세그먼트를 채점할 시간 대기
        Thread.sleep(150)

        // 2) 2.85s..3.95s TV/타인 목소리 흘려줌 -> 3.95s~ 무음 전환 (실제 타인 창 채점 완료 대기 포함)
        while (end < (3.95 * sr).toInt()) {
            end += chunk
            assertFalse(session.onVadFrame(0.85f, end))
        }
        // 내 목소리 끝(2.15s) 기준 hangover(2.0s)가 지났으므로 TV 소리 직후 무음 시 Auto-stop 발동해야 함
        var fired = false
        while (end < (5.2 * sr).toInt()) {
            end += chunk
            if (session.onVadFrame(0.05f, end)) {
                fired = true
                break
            }
            Thread.sleep(5)
        }
        assertTrue("TV 소리 이후에도 타겟 무음 기준 Auto-stop이 발동해야 함", fired)

        // 3) 세그먼트 확정 마진(0.35s) 이후(5.6s까지) 침묵 진행 후 TV 구간 스트리밍 마스크 확인
        while (end < (5.6 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.05f, end)
        }
        Thread.sleep(150)
        val tvFrom = (2.9 * sr).toInt()
        val tvTo = (3.9 * sr).toInt()
        val maskedChunk = session.maskStreamingChunk(tvFrom, tvTo, pcm.copyOfRange(tvFrom, tvTo))
        assertTrue("확정된 비타겟 스트리밍 구간은 0으로 마스킹되어야 함", maskedChunk.all { it == 0.toShort() })

        val finalRes = session.finishAndApply(pcm)
        assertTrue(finalRes.keepRanges.isNotEmpty())
        assertEquals(1500.toShort(), finalRes.samples[minOf(finalRes.samples.lastIndex, sr)])
    }

    /** 2026-11-25 폰 로그: 본인 목소리가 기준 아래로 채점되는 동안 숨 한 번(0.2초)에 문장 중간에서 끝났다. */
    @Test fun `own voice scoring low does not end the take at a short breath, only at a pause`() {
        val hangover = (2.2 * sr).toInt()
        val session = SpeakerGateSession(
            scorer = { start, _ -> if (start < 2 * sr) 0.45f else 0.15f },
            vadAutoStop = true,
            hangoverSamples = hangover,
        )
        var end = 0
        fun feed(untilS: Double, prob: Float): Boolean {
            var fired = false
            while (end < (untilS * sr).toInt()) {
                end += chunk
                if (session.onVadFrame(prob, end)) fired = true
                Thread.sleep(1)
            }
            return fired
        }
        // 2초까지 인식된 목소리, 그 뒤 4초는 같은 사람인데 낮게 채점됨. 중간에 0.2초·0.4초 숨.
        assertFalse(feed(5.0, 0.9f))
        assertFalse("0.2초 숨에 끝나면 안 됨", feed(5.2, 0.05f))
        assertFalse(feed(6.0, 0.9f))
        assertFalse("0.4초 숨에 끝나면 안 됨", feed(6.4, 0.05f))
        assertFalse(feed(7.0, 0.9f))
        // 말이 실제로 멈추면 0.7초쯤에서 끝난다(대기 2.2초를 다시 세지 않음).
        assertFalse(feed(7.5, 0.05f))
        assertTrue("말이 멈춘 뒤에는 끝나야 함", feed(8.0, 0.05f))
        session.finishAndApply(makeConstantPcm(end))
    }

    @Test fun `finishAndApply는 전체 길이의 마스킹 배열과 세그먼트 점수 요약을 유지한다`() {
        val total = 5 * sr
        val pcm = makeConstantPcm(total, amp = 2400)
        // 0.3..1.5s 내 목소리(0.65), 2.5..4.0s 타인 목소리(0.11)
        val probs = probsForIntervals(total, (0.3 * sr).toInt() to (1.5 * sr).toInt(), (2.5 * sr).toInt() to (4.0 * sr).toInt())
        val session = SpeakerGateSession(
            scorer = { start, _ -> if (start < 2 * sr) 0.65f else 0.11f },
            vadAutoStop = false,
            hangoverSamples = 2 * sr,
            label = "mic-gate",
        )
        assertFalse(session.hasTargetVoice())
        for (i in probs.indices) {
            session.onVadFrame(probs[i], (i + 1) * chunk)
        }
        // 녹음 중 백그라운드 채점으로 hasTargetVoice()가 켜지는지 확인
        val deadline = System.currentTimeMillis() + 500
        while (!session.hasTargetVoice() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(session.hasTargetVoice())
        // 0.3..1.5s가 내 목소리였으므로 1.4s 시점에는 활성, 4.0s(타인 구간) 시점에는 내 목소리 경과 > hangover라 비활성
        assertFalse(session.isTargetActiveNow(total))
        val res = session.finishAndApply(pcm)
        assertEquals(total, res.maskedFull.size)
        assertEquals(2400.toShort(), res.maskedFull[(0.9 * sr).toInt()])
        assertEquals(0.toShort(), res.maskedFull[(3.2 * sr).toInt()])
        assertTrue(session.summary().startsWith("gate(mic-gate):"))

        val segs = SpeakerGate.activeSegments(probs, total)
        val scored = segs.flatMap { seg ->
            SpeakerGate.scoreSegment(seg.start, seg.end) { start, _ -> if (start < 2 * sr) 0.65f else 0.11f }
        }
        val fmt = SpeakerGate.formatSegmentScores(segs, scored)
        assertTrue(fmt, fmt.contains("0.65..0.65") && fmt.contains("0.11..0.11"))
    }

    @Test fun `isTargetActiveNow는 원음에서 내 목소리가 이어지는 동안만 참이다`() {
        val session = SpeakerGateSession(
            scorer = { _, _ -> 0.52f },
            vadAutoStop = false,
            hangoverSamples = (2.2 * sr).toInt(),
            label = "mic-gate",
        )
        var end = 0
        while (end < (2.0 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.9f, end)
        }
        val deadline = System.currentTimeMillis() + 500
        while (!session.hasTargetVoice() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("말하는 중에는 참", session.isTargetActiveNow(end))
        assertFalse("말이 0.8s 쉰 뒤에는 거짓", session.isTargetActiveNow(end + (0.8 * sr).toInt()))
        session.discard()
    }

    /**
     * 2026-12-10 폰 로그(32.6s 발화) 재현: 쉬지 않고 이어지는 본인 세그먼트 끝부분에서 CAM++가
     * 2.2초 이상 일시 저점수(0.10..0.32)로 떨어져도 isTargetActiveNow는 참을 유지해 VoxLock 탈락 시
     * 조기 종료를 막고 원음 전환을 허용해야 한다. 반면 0.5s 쉼 뒤에 시작된 타인 세그먼트는 거짓이어야 한다.
     */
    @Test fun `단일 연속 세그먼트 끝 저점수는 활성 유지하고 쉼 뒤 타인 세그먼트는 비활성이다`() {
        val hangover = (2.2 * sr).toInt()
        val session = SpeakerGateSession(
            scorer = { start, _ -> if (start < (2.0 * sr).toInt()) 0.50f else 0.15f },
            vadAutoStop = false,
            hangoverSamples = hangover,
            label = "mic-gate",
        )
        var end = 0
        // 0..5.2s: 쉼 없이 이어지는 단일 세그먼트 (2.0s 이후 3.2s 동안 hangover 초과 저점수)
        while (end < (5.2 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.9f, end)
            if (end % (8 * chunk) == 0) Thread.sleep(2)
        }
        val deadline = System.currentTimeMillis() + 500
        while (!session.hasTargetVoice() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        Thread.sleep(50)
        assertTrue("단일 연속 세그먼트 내 일시 저점수 구간은 활성 유지", session.isTargetActiveNow(end))

        // 0.5s(> MAX_GAP 0.30s) 쉼 뒤 타인 세그먼트 5.7..7.0s 유입
        while (end < (5.7 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.05f, end)
        }
        while (end < (7.0 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.9f, end)
            if (end % (8 * chunk) == 0) Thread.sleep(2)
        }
        Thread.sleep(50)
        assertFalse("0.30s 초과 쉼 뒤 시작된 별도 타인 세그먼트는 비활성", session.isTargetActiveNow(end))
        session.discard()
    }

    @Test fun `AudioRecorder 원음 전환 판정은 말 도중 분리 무음과 대기 시간 경계를 정확히 반영한다`() {
        assertEquals((2.0 * sr).toInt(), AudioRecorder.midSpeechSwitchSamples((2.2 * sr).toInt()))
        assertEquals((1.6 * sr).toInt(), AudioRecorder.midSpeechSwitchSamples((1.6 * sr).toInt()))
        assertEquals((1.5 * sr).toInt(), AudioRecorder.midSpeechSwitchSamples((0.8 * sr).toInt()))

        assertTrue(
            AudioRecorder.shouldSwitchIsolationToMic(
                speechStarted = true,
                isoSilenceSamples = (2.0 * sr).toLong(),
                hangoverSamples = (2.2 * sr).toInt(),
                targetActiveNow = true,
                unheardSeconds = 0.0,
                hasTargetVoice = true,
            ),
        )
        assertFalse(
            AudioRecorder.shouldSwitchIsolationToMic(
                speechStarted = true,
                isoSilenceSamples = (2.0 * sr).toLong(),
                hangoverSamples = (2.2 * sr).toInt(),
                targetActiveNow = false,
                unheardSeconds = 0.1,
                hasTargetVoice = true,
            ),
        )
    }

    @Test fun `프로필 슬롯과 실제 라우팅 마이크 종류의 불일치를 양방향으로 감지한다`() {
        assertFalse(AudioRecorder.isProfileSlotRoutingMismatch(VoiceLockManager.ProfileSlot.BUILTIN, routedExternal = false))
        assertTrue(AudioRecorder.isProfileSlotRoutingMismatch(VoiceLockManager.ProfileSlot.BUILTIN, routedExternal = true))
        assertFalse(AudioRecorder.isProfileSlotRoutingMismatch(VoiceLockManager.ProfileSlot.EXTERNAL, routedExternal = true))
        assertTrue(AudioRecorder.isProfileSlotRoutingMismatch(VoiceLockManager.ProfileSlot.EXTERNAL, routedExternal = false))
    }

    /**
     * 2026-12-03 폰 로그 재현: 내 목소리만(VoxLock)이 10.3초 전체를 정상 통과시켰는데,
     * 원음 mic-gate가 40창 중 1창(4.9~5.9s, 0.40)만 임계치를 넘긴 경우 trimTails=false로
     * 확인된 본인 세그먼트 전체를 보존하고, 별도 타인 세그먼트만 마스킹해야 한다.
     */
    @Test fun `trimTails가 false이면 단일 hit 세그먼트 전체를 보존하고 독립 타인 세그먼트만 마스킹한다`() {
        val total = 15 * sr
        val pcm = makeConstantPcm(total, amp = 3000)
        val mySeg = (0.2 * sr).toInt() to (10.5 * sr).toInt()
        val otherSeg = (11.5 * sr).toInt() to (14.0 * sr).toInt()
        val probs = probsForIntervals(total, mySeg, otherSeg)
        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(2, segs.size)

        val scored = ArrayList<SpeakerGate.ScoredWindow>()
        for (seg in segs) {
            scored += SpeakerGate.scoreSegment(seg.start, seg.end) { start, _ ->
                val sec = start.toFloat() / sr
                when {
                    sec in 4.9f..5.15f -> 0.40f // 40창 중 단 1창만 0.35 이상
                    sec < 10.6f -> 0.14f
                    else -> 0.08f
                }
            }
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored, trimTails = false)
        assertEquals(1, res.keepRanges.size)
        // 본인 세그먼트 앞·중간·뒤 모두 보존됨
        assertEquals(3000.toShort(), res.samples[(1.0 * sr).toInt()])
        assertEquals(3000.toShort(), res.samples[(5.4 * sr).toInt()])
        assertEquals(3000.toShort(), res.samples[(9.5 * sr).toInt()])
        // 별도 타인 세그먼트는 여전히 0으로 마스킹됨
        assertEquals(0.toShort(), res.samples[(12.8 * sr).toInt()])
    }

    /**
     * 2026-12-14 폰 로그(bt_sco EV6, 77.4s) 재현: VoxLock 정상 통과 중 앞 세그먼트는 0.35 이상을
     * 넘겼지만 마지막 5.5s 세그먼트 최고점이 0.29로 떨어졌을 때, trimTails=false 보조 게이트가
     * maskStreamingChunk와 같은 fallbackSim(0.25) 기준으로 마지막 세그먼트를 보존하고
     * 확실한 타인 세그먼트(< 0.25)만 마스킹해야 한다.
     */
    @Test fun `trimTails가 false일 때 앞 세그먼트 통과 후 0_25에서 0_34 사이 꼬리 세그먼트도 보존하고 0_25 미만만 마스킹한다`() {
        val total = 15 * sr
        val pcm = makeConstantPcm(total, amp = 2600)
        val firstSeg = (0.3 * sr).toInt() to (3.5 * sr).toInt()
        val otherSeg = (5.0 * sr).toInt() to (7.5 * sr).toInt()
        val tailSeg = (9.0 * sr).toInt() to (14.0 * sr).toInt()
        val probs = probsForIntervals(total, firstSeg, otherSeg, tailSeg)
        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(3, segs.size)

        val scored = ArrayList<SpeakerGate.ScoredWindow>()
        for (seg in segs) {
            scored += SpeakerGate.scoreSegment(seg.start, seg.end) { start, _ ->
                val sec = start.toFloat() / sr
                when {
                    sec < 4.0f -> 0.42f // 앞 본인 세그먼트 (>= 0.35)
                    sec < 8.0f -> 0.11f // 타인 세그먼트 (< 0.25)
                    sec < 13.0f -> 0.20f // 마지막 본인 세그먼트 대부분 저점수
                    else -> 0.29f // 마지막 창 최고점 0.29 (0.25..0.34)
                }
            }
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored, trimTails = false)
        assertEquals(2, res.keepRanges.size)
        assertEquals(2600.toShort(), res.samples[(1.8 * sr).toInt()])
        assertEquals(0.toShort(), res.samples[(6.2 * sr).toInt()])
        assertEquals(2600.toShort(), res.samples[(12.5 * sr).toInt()])
    }

    @Test fun `규칙 B 꼬리 트리밍은 경계 확장에 fallbackSim 히스테리시스를 써 저점수 본인 앞뒤를 살린다`() {
        val total = 6 * sr
        val pcm = makeConstantPcm(total, amp = 2200)
        val seg = (0.2 * sr).toInt() to (5.5 * sr).toInt()
        val probs = probsForIntervals(total, seg)
        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(1, segs.size)

        // 0.2..1.2s: 타인(0.10), 1.2..2.2s: 본인 저점수(0.29), 2.2..3.6s: 본인 확신(0.55), 3.6..4.4s: 본인 저점수(0.28), 4.4..5.5s: 타인(0.09)
        val scored = SpeakerGate.scoreSegment(segs[0].start, segs[0].end) { start, _ ->
            val sec = start.toFloat() / sr
            when {
                sec < 1.1f -> 0.10f
                sec < 2.1f -> 0.29f
                sec < 3.5f -> 0.55f
                sec < 4.3f -> 0.28f
                else -> 0.09f
            }
        }

        val res = SpeakerGate.applyGateMask(pcm, probs, scored, trimTails = true)
        assertEquals(1, res.keepRanges.size)
        // 확실한 타인 꼬리(< 0.25)는 마스킹됨
        assertEquals(0.toShort(), res.samples[(0.4 * sr).toInt()])
        assertEquals(0.toShort(), res.samples[(5.2 * sr).toInt()])
        // 경계 아래 본인 저점수(0.28..0.29) 구간은 보존됨
        assertEquals(2200.toShort(), res.samples[(1.6 * sr).toInt()])
        assertEquals(2200.toShort(), res.samples[(4.0 * sr).toInt()])
    }

    @Test fun `규칙 B 꼬리 트리밍은 마지막 통과 창 뒤 짧은 어미 꼬리는 자르지 않고 끝까지 보존한다`() {
        val total = 4 * sr
        val pcm = makeConstantPcm(total, amp = 2200)
        // 0.2..3.0s 단일 발화 (SEG_PAD 0.15s 포함 seg.end ≈ 3.16s)
        val seg = (0.2 * sr).toInt() to (3.0 * sr).toInt()
        val probs = probsForIntervals(total, seg)
        val segs = SpeakerGate.activeSegments(probs, total)
        assertEquals(1, segs.size)

        // 마지막 1~2창(start >= 2.0s)이 문장 끝 어조 하락·무음 혼입으로 edgeSim(0.25) 미만(0.14)으로 떨어진 상황
        val scored = SpeakerGate.scoreSegment(segs[0].start, segs[0].end) { start, _ ->
            if (start < (2.0 * sr).toInt()) 0.62f else 0.14f
        }
        val lastPassedEnd = scored.filter { it.similarity >= SpeakerGate.FALLBACK_SIM }.maxOf { it.end }
        val remainingTail = segs[0].end - lastPassedEnd
        assertTrue("테스트 조건: 남은 꼬리가 0보다 크고 SHORT_TAIL_KEEP_SAMPLES 이하", remainingTail in 1..SpeakerGate.SHORT_TAIL_KEEP_SAMPLES)

        val res = SpeakerGate.applyGateMask(pcm, probs, scored, trimTails = true)
        assertEquals(1, res.keepRanges.size)
        assertEquals(segs[0].end, res.keepRanges[0].end)
        // 문장 끝(2.9s)이 0으로 잘리지 않고 보존되어야 함
        assertEquals(2200.toShort(), res.samples[(2.9 * sr).toInt()])
    }

    @Test fun `allowAutoStop이 false인 동안에는 조기 자동 중지하지 않고 이후 활성화 시 정상 발동한다`() {
        val hangover = (2.2 * sr).toInt()
        val session = SpeakerGateSession(
            scorer = { start, _ -> if (start < (1.5 * sr).toInt()) 0.45f else 0.12f },
            vadAutoStop = true,
            hangoverSamples = hangover,
            label = "mic-gate",
        )
        var end = 0
        fun feed(untilS: Double, prob: Float, allowAutoStop: Boolean): Boolean {
            var fired = false
            while (end < (untilS * sr).toInt()) {
                end += chunk
                if (session.onVadFrame(prob, end, allowAutoStop = allowAutoStop)) fired = true
                Thread.sleep(1)
            }
            return fired
        }

        // 0..1.5s 본인(0.45), 1.5..5.0s 저점수(0.12), 5.0..6.0s 1.0초 쉼 -> allowAutoStop=false라 끊기지 않아야 함
        assertFalse(feed(5.0, 0.9f, allowAutoStop = false))
        assertFalse("VoxLock 정상 통과 중에는 mic-gate가 0.7초+ 쉼에서 끊으면 안 됨", feed(6.0, 0.05f, allowAutoStop = false))
        // 이후 원음 전환/unheard 상태로 allowAutoStop=true가 되면 정상적으로 자동 중지 발동
        assertTrue("allowAutoStop=true 전환 후에는 자동 중지가 정상 발동해야 함", feed(6.5, 0.05f, allowAutoStop = true))
        session.discard()
    }

    @Test fun `discard 이후나 동시 종료 중 onVadFrame 호출 시 RejectedExecutionException 없이 안전하고 onClose가 1회 호출된다`() {
        var closedCount = 0
        val session = SpeakerGateSession(
            scorer = { _, _ -> 0.5f },
            vadAutoStop = true,
            hangoverSamples = 2 * sr,
            onClose = { closedCount++ },
        )
        var end = 0
        for (i in 0 until 20) {
            end += chunk
            session.onVadFrame(0.9f, end)
        }
        session.discard()
        session.discard()
        // 종료 후에도 onVadFrame 호출이 크래시 없이 false를 반환해야 함
        for (i in 0 until 10) {
            end += chunk
            assertFalse(session.onVadFrame(0.9f, end))
        }
        assertEquals(1, closedCount)
    }

    @Test fun `다중 세그먼트 녹음에서 커서 진행과 HashSet 조회로 각 창을 중복 채점하지 않고 결과를 유지한다`() {
        val total = 10 * sr
        val pcm = makeConstantPcm(total, amp = 2000)
        // 3개 독립 세그먼트: 0.3..1.5s(본인), 3.0..4.5s(타인), 6.0..7.5s(본인)
        val probs = probsForIntervals(
            total,
            (0.3 * sr).toInt() to (1.5 * sr).toInt(),
            (3.0 * sr).toInt() to (4.5 * sr).toInt(),
            (6.0 * sr).toInt() to (7.5 * sr).toInt(),
        )
        val counts = java.util.concurrent.ConcurrentHashMap<Long, Int>()
        val session = SpeakerGateSession(
            scorer = { start, len ->
                val key = (start.toLong() shl 32) or ((start + len).toLong() and 0xFFFF_FFFFL)
                counts.merge(key, 1, Int::plus)
                if (start in (2.5 * sr).toInt()..(5.0 * sr).toInt()) 0.09f else 0.72f
            },
            vadAutoStop = false,
            hangoverSamples = 2 * sr,
        )
        for (i in probs.indices) {
            session.onVadFrame(probs[i], (i + 1) * chunk)
            if (i % 16 == 0) Thread.sleep(2)
        }
        Thread.sleep(150)

        // maskStreamingChunk에 rawSlice보다 큰 to가 들어와도 경계 초과 예외 없이 동작해야 함
        val sliceFrom = (3.0 * sr).toInt()
        val shortSlice = ShortArray(sr / 2) { 2000 }
        val masked = session.maskStreamingChunk(sliceFrom, sliceFrom + 2 * sr, shortSlice)
        assertEquals(shortSlice.size, masked.size)
        assertTrue(masked.all { it == 0.toShort() })

        val res = session.finishAndApply(pcm)
        assertEquals(2, res.keepRanges.size)
        assertEquals(2000.toShort(), res.maskedFull[(0.9 * sr).toInt()])
        assertEquals(0.toShort(), res.maskedFull[(3.7 * sr).toInt()])
        assertEquals(2000.toShort(), res.maskedFull[(6.7 * sr).toInt()])
        assertTrue("동일 창은 1회만 채점되어야 함: $counts", counts.values.all { it == 1 })
    }

    @Test fun `applyGateMaskInPlace는 비파괴 applyGateMask와 비트 단위로 동일한 결과를 낸다`() {
        val total = 6 * sr
        val src = ShortArray(total) { ((it * 131) % 5000 - 2500).toShort() }
        val seg1 = (0.2 * sr).toInt() to (2.4 * sr).toInt()
        val seg2 = (3.4 * sr).toInt() to (5.2 * sr).toInt()
        val probs = probsForIntervals(total, seg1, seg2)
        val segs = SpeakerGate.activeSegments(probs, total)
        val scored = ArrayList<SpeakerGate.ScoredWindow>()
        for (seg in segs) {
            scored += SpeakerGate.scoreSegment(seg.start, seg.end) { start, _ ->
                val sec = start.toFloat() / sr
                when {
                    sec < 0.7f -> 0.10f
                    sec < 2.2f -> 0.66f
                    else -> 0.08f
                }
            }
        }

        val copyRes = SpeakerGate.applyGateMask(src, probs, scored, trimTails = true)
        val inPlaceBuf = src.copyOf()
        val inPlaceRes = SpeakerGate.applyGateMaskInPlace(inPlaceBuf, probs, scored, trimTails = true)

        assertEquals(copyRes.keepRanges, inPlaceRes.keepRanges)
        assertEquals(copyRes.trimStart, inPlaceRes.trimStart)
        assertEquals(copyRes.trimEnd, inPlaceRes.trimEnd)
        assertTrue("제자리 마스킹 결과 배열이 원본과 동일해야 함", copyRes.samples.contentEquals(inPlaceRes.samples))
    }

    @Test fun `discard는 백그라운드 채점이 끝난 뒤에만 onClose를 1회 호출한다`() {
        val scorerEntered = java.util.concurrent.CountDownLatch(1)
        val releaseScorer = java.util.concurrent.CountDownLatch(1)
        val closedLatch = java.util.concurrent.CountDownLatch(1)
        val closedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val closedWhileScoring = java.util.concurrent.atomic.AtomicBoolean(false)
        val inScorer = java.util.concurrent.atomic.AtomicBoolean(false)

        val session = SpeakerGateSession(
            scorer = { _, _ ->
                inScorer.set(true)
                scorerEntered.countDown()
                try {
                    // shutdownNow 인터럽트를 무시하고 느린 JNI 추론처럼 일정 시간 머문다.
                    val deadline = System.nanoTime() + 180_000_000L
                    while (System.nanoTime() < deadline && releaseScorer.count > 0) {
                        try {
                            releaseScorer.await(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            // 네이티브 JNI 호출 중 인터럽트가 바로 풀리지 않는 상황 모사
                        }
                    }
                    0.5f
                } finally {
                    inScorer.set(false)
                }
            },
            vadAutoStop = false,
            hangoverSamples = 2 * sr,
            onClose = {
                if (inScorer.get()) closedWhileScoring.set(true)
                closedCount.incrementAndGet()
                closedLatch.countDown()
            },
        )

        var end = 0
        while (end < (1.2 * sr).toInt()) {
            end += chunk
            session.onVadFrame(0.9f, end)
        }
        assertTrue("백그라운드 채점이 시작되어야 함", scorerEntered.await(1, java.util.concurrent.TimeUnit.SECONDS))

        session.discard()
        releaseScorer.countDown()
        assertTrue("채점 종료 후 onClose가 호출되어야 함", closedLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse("scorer 실행 도중 onClose가 먼저 호출되면 안 됨", closedWhileScoring.get())
        assertEquals(1, closedCount.get())
    }
}
