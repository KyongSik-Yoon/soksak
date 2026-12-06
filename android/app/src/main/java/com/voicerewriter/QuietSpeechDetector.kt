package com.voicerewriter

/**
 * End-of-speech detection for Quiet mode, by loudness relative to the room instead of by the
 * Silero voice detector.
 *
 * Silero is trained on voiced speech. Whispering (no vocal-fold buzz) can score under its
 * thresholds, which made the normal take auto-stop while the user was still whispering and
 * trim whispered words off the ends. Here a frame counts as speech when it is clearly louder
 * than the room's noise floor (> [SPEECH_OVER_FLOOR]x, ~8 dB), whatever it sounds like.
 *
 * The floor follows the quietest frames quickly and creeps up only slowly (time constant
 * ~30s), so a pause between words pulls it down to the room while continuous whispering
 * can't drag it up to its own level. Pure and per-frame, so it is unit-tested directly.
 *
 * Three things real takes needed (20 whispered takes from the phone, 2026-11-11, on which the
 * plain-loudness version never fired once):
 * - Only 500-2500 Hz is measured ([feedPcm]). Room rumble under 500 Hz was 15-20 dB louder
 *   than the whisper and moved by more than the whisper added, so full-band loudness could
 *   not tell them apart; in this band the room sat steady and whispers stood 6-16 dB over it.
 * - The first [STARTUP_SAMPLES] are ignored. The microphone opens with a zero frame and a
 *   quarter second of near-silence; seeding the floor from that put it ~40 dB under the room,
 *   and with the slow creep every later frame counted as speech.
 * - Speech needs [MIN_RUN_SAMPLES] in a row, so a click does not restart the wait.
 */
class QuietSpeechDetector(private val hangoverSamples: Int, private val minSpeechSamples: Int) {
    companion object {
        const val SPEECH_OVER_FLOOR = 2.5f
        /** Below this RMS (~-70 dBFS) nothing is speech, however quiet the room is. */
        const val ABS_MIN_SPEECH = 3e-4f
        private const val FLOOR_MIN = 1e-5f
        private const val FRAME = 320
        /** Microphone start-up: not room, not speech. */
        const val STARTUP_SAMPLES = (0.3 * 16_000).toInt()
        /** A sound shorter than this (~0.1s) is a click, not a word. */
        const val MIN_RUN_SAMPLES = 1500
        /** Speech stretches remembered for [summary]. */
        const val BURSTS_KEPT = 12

        // 2nd-order Butterworth sections at 16 kHz: high-pass 500 Hz, low-pass 2500 Hz.
        private val HP = biquad(highPass = true, hz = 500.0)
        private val LP = biquad(highPass = false, hz = 2500.0)

        /** RBJ cookbook biquad, Q = 1/sqrt(2); returns b0, b1, b2, a1, a2 (a0 = 1). */
        private fun biquad(highPass: Boolean, hz: Double): DoubleArray {
            val w = 2 * Math.PI * hz / 16_000
            val alpha = kotlin.math.sin(w) / (2 * 0.70710678)
            val c = kotlin.math.cos(w)
            val b = if (highPass) doubleArrayOf((1 + c) / 2, -(1 + c), (1 + c) / 2) else doubleArrayOf((1 - c) / 2, 1 - c, (1 - c) / 2)
            val a0 = 1 + alpha
            return doubleArrayOf(b[0] / a0, b[1] / a0, b[2] / a0, -2 * c / a0, (1 - alpha) / a0)
        }

        /**
         * Whether [samples] hold at least [minRunSamples] of voice in a row by this detector's
         * loudness rule. Quiet mode's stand-in for Silero when deciding if a window was silent,
         * since Silero does not hear whispers.
         */
        fun hasSpeech(samples: FloatArray, minRunSamples: Int = 16_000 / 10): Boolean {
            val d = QuietSpeechDetector(Int.MAX_VALUE, Int.MAX_VALUE)
            var run = 0
            var i = 0
            while (i + FRAME <= samples.size) {
                var sum = 0.0
                for (j in i until i + FRAME) { val v = d.band(samples[j].toDouble()); sum += v * v }
                d.feed(kotlin.math.sqrt(sum / FRAME).toFloat(), i + FRAME, FRAME)
                run = if (d.lastFrameSpeech) run + FRAME else 0
                if (run >= minRunSamples) return true
                i += FRAME
            }
            return false
        }
    }

    var floor = -1f
        private set
    private var speechSamples = 0
    private var lastSpeech = 0
    private var runSamples = 0
    private var fired = false

    /** A stretch that counted as speech: where it began, how long, its loudest frame over the floor, the floor then. */
    private class Burst(val start: Int, val samples: Int, val peakOverFloor: Float, val floor: Float)
    private val bursts = ArrayDeque<Burst>()
    private var burstOpen = false
    private var runStart = 0
    private var runPeak = 0f
    private var runFloor = 0f
    private var floorMin = -1f

    /**
     * What the detector saw, for the log line a take leaves when it ends at sample [end]: was
     * a silence allowed to end it (enough speech heard), how long since the last speech, the
     * noise floor (dBFS in the measured band, now and at its lowest), and the last
     * [BURSTS_KEPT] stretches that counted as speech as `start+length peak-over-floor@floor`.
     * A take that would not end shows here as short bursts after the words stopped (a sound
     * restarting the wait) or as a floor that fell under the room.
     */
    fun summary(end: Int): String {
        fun sec(samples: Int) = "%.1f".format(samples / 16_000.0)
        fun db(v: Float) = kotlin.math.round(20 * kotlin.math.log10(maxOf(v, 1e-6f))).toInt()
        val list = bursts.joinToString(" ") { "${sec(it.start)}+${sec(it.samples)}s ${db(it.peakOverFloor)}dB@${db(it.floor)}" }
        return "armed=${speechSamples >= minSpeechSamples} speech=${sec(speechSamples)}s sinceSpeech=${sec(end - lastSpeech)}s " +
            "floor=${db(floor)}dB min=${db(floorMin)}dB bursts: $list"
    }

    // Filter state: x[n-1], x[n-2], y[n-1], y[n-2] for each section.
    private val hp = DoubleArray(4)
    private val lp = DoubleArray(4)

    private fun section(c: DoubleArray, z: DoubleArray, x: Double): Double {
        val y = c[0] * x + c[1] * z[0] + c[2] * z[1] - c[3] * z[2] - c[4] * z[3]
        z[1] = z[0]; z[0] = x; z[3] = z[2]; z[2] = y
        return y
    }

    /**
     * How far through the hangover the current silence is at sample [end], 0..1; 0 until
     * enough speech has been heard for a silence to end the take.
     */
    fun silenceFraction(end: Int): Float =
        if (speechSamples < minSpeechSamples) 0f else ((end - lastSpeech).toFloat() / hangoverSamples).coerceIn(0f, 1f)

    /** One sample (-1..1) through the 500-2500 Hz band. */
    private fun band(x: Double): Double = section(LP, lp, section(HP, hp, x))

    /** [feed] for raw microphone samples: the level is taken in the 500-2500 Hz band. */
    fun feedPcm(buf: ShortArray, n: Int, end: Int): Boolean = feedPcm(buf, 0, n, end)

    /** 오프셋 기반 오버로드: 프레임별 `copyOfRange` 할당 없이 슬라이스를 직접 처리한다. */
    fun feedPcm(buf: ShortArray, offset: Int, len: Int, end: Int): Boolean {
        if (len <= 0) return false
        var sum = 0.0
        for (i in offset until offset + len) { val v = band(buf[i] / 32768.0); sum += v * v }
        return feed(kotlin.math.sqrt(sum / len).toFloat(), end, len)
    }
    /** Whether the frame last given to [feed] counted as speech. */
    var lastFrameSpeech = false
        private set

    /**
     * Feed one frame's RMS (0..1) whose last sample is [end] (sample index from take start)
     * and that is [n] samples long. True exactly once: when the speaker has gone quiet for the
     * hangover after enough speech.
     */
    fun feed(rms: Float, end: Int, n: Int): Boolean {
        if (end <= STARTUP_SAMPLES) { lastFrameSpeech = false; return false }
        floor = when {
            floor < 0f -> maxOf(rms, FLOOR_MIN)
            rms < floor -> maxOf(floor * 0.7f + rms * 0.3f, FLOOR_MIN)
            else -> floor * 0.999f + rms * 0.001f
        }
        if (floorMin < 0f || floor < floorMin) floorMin = floor
        lastFrameSpeech = rms > floor * SPEECH_OVER_FLOOR && rms > ABS_MIN_SPEECH
        if (lastFrameSpeech) {
            if (runSamples == 0) { runStart = end - n; runPeak = 0f; runFloor = floor }
            if (floor > 0f && rms / floor > runPeak) runPeak = rms / floor
        }
        runSamples = if (lastFrameSpeech) runSamples + n else 0
        if (runSamples >= MIN_RUN_SAMPLES) {
            if (burstOpen) bursts.removeLast() else if (bursts.size == BURSTS_KEPT) bursts.removeFirst()
            bursts.addLast(Burst(runStart, runSamples, runPeak, runFloor))
            burstOpen = true
            speechSamples += n
            lastSpeech = end
        } else if (!lastFrameSpeech) {
            burstOpen = false
        }
        if (!fired && speechSamples >= minSpeechSamples && end - lastSpeech >= hangoverSamples) {
            fired = true
            return true
        }
        return false
    }
}
