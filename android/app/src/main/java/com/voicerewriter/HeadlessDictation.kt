package com.voicerewriter

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.voicerewriter.textproc.VocabCorrector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dictation without RewriteActivity: record, transcribe and insert from the bubble's own
 * foreground service, so nothing takes window focus from the app being typed into.
 *
 * Why the sheet existed: on Android 14+ the microphone is a while-in-use permission, and a
 * background overlay cannot *create* a microphone foreground service. But a service that was
 * put into the foreground with the microphone type while our UI was visible keeps that
 * capability. [BubbleService] does exactly that whenever it can ([BubbleService.micReady]); this
 * class only runs when it did, and otherwise the caller falls back to the sheet.
 *
 * Scope, deliberately narrow: on-device STT, auto-insert, no review sheet and no LLM polish
 * (the polish model is English-tuned; Korean dictation runs with it off). Everything else —
 * write-ahead audio, vocab bias and correction, history — matches the sheet's voice path.
 *
 * If the OS hands us a silenced microphone anyway (an OEM that revokes it in the background),
 * the take is abandoned within [SILENT_PROBE_MS], [BubbleService.micReady] is cleared, and the
 * sheet takes over, so the failure costs one re-spoken sentence rather than a lost one.
 */
object HeadlessDictation {

    private const val TAG = "HeadlessDictation"
    private const val SILENT_PROBE_MS = 700L
    private const val UNHEARD_HOLD_MS = 1000L
    private const val PROGRESS_TICK_MS = 50L
    internal const val STREAM_FALLBACK_MIN_SAMPLES = AudioRecorder.SAMPLE_RATE

    /**
     * 스트리밍 결과가 예외([streamResult] == null)이거나, 1초 이상 오디오가 남아 있는데 빈 문자열을
     * 냈으면 홈 미완료로 넘기기 전에 전체 오디오 디코드(Retry와 동일 경로)로 1회 구제한다.
     */
    internal fun shouldFallbackWholeTake(streamResult: String?, sampleCount: Int): Boolean =
        streamResult == null || (streamResult.isBlank() && sampleCount >= STREAM_FALLBACK_MIN_SAMPLES)

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var recorder: AudioRecorder? = null
    private var streaming: StreamingWhisper? = null
    private var ampJob: Job? = null
    private var hostPkg: String = ""
    private var startMs = 0L

    @Volatile var active = false
        private set

    /** Whether a headless take can start right now. Cheap; called on every bubble gesture. */
    fun canRun(ctx: Context, s: Settings): Boolean =
        s.headlessRecording &&
            BubbleService.micReady &&
            OpenWisprAccessibilityService.isEnabled &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            OnDeviceStt.isReady(ctx, s.sttModel)

    /**
     * Start a take. Returns false (having done nothing) if the recorder could not start, so
     * the caller can open the sheet instead. Main thread.
     */
    fun start(ctx: Context, s: Settings, onSilentMic: () -> Unit): Boolean {
        if (active) return true
        val app = ctx.applicationContext
        val rec = AudioRecorder(app)
        hostPkg = OpenWisprAccessibilityService.lastHostPackage.orEmpty()
        startMs = System.currentTimeMillis()
        try {
            rec.start(
                vadAutoStop = s.vadAutoStop,
                hangoverSeconds = s.autoStopSeconds,
                quiet = s.quietMode,
                speakerGate = s.speakerGate,
                voiceIsolation = s.voiceIsolation,
                onAutoStop = { stop(app, s) },
            )
        } catch (e: Exception) {
            Log.w(TAG, "recorder failed to start", e)
            return false
        }
        recorder = rec
        active = true
        // Whisper: start decoding at each pause while the user is still talking.
        streaming = if (s.pipelinedWhisper) {
            var cached: String? = null
            var loaded = false
            StreamingWhisper(app, s, rec, scope) {
                if (!loaded) {
                    val vocab = VocabRepository(app).get()
                    cached = if (vocab.isEmpty()) null else VocabCorrector.biasPrompt(vocab)
                    loaded = true
                }
                cached
            }.also { it.start() }
        } else null
        BubbleService.instance?.showRecording()
        BubbleService.recordingStopper = { stop(app, s) }

        ampJob = scope.launch {
            var unheard = false
            var unheardShownAt = 0L
            while (isActive && rec.isRecording) {
                val raw = rec.amplitude()
                BubbleService.instance?.showAmplitude(raw)
                // "No voice" stays for at least a second once shown: it came and went in 0.2s.
                val now = rec.voiceUnheard
                val clock = android.os.SystemClock.uptimeMillis()
                if (now && !unheard || !now && unheard && clock - unheardShownAt >= UNHEARD_HOLD_MS) {
                    unheard = now
                    if (now) unheardShownAt = clock
                    Log.i(TAG, if (unheard) "voice isolation is passing no voice" else "voice isolation hears the voice again")
                    BubbleService.instance?.showVoiceUnheard(unheard)
                }
                DictationStatus.silence.value = rec.silenceProgress()
                if (!rec.micDeliveredNonZero && rec.openForMs > SILENT_PROBE_MS) {
                    // A live microphone is never digital zero for this long; a silenced one is.
                    // Timed from when it opened: model loading in start() once used up the 0.7s
                    // and sent every take to the sheet, with no progress ring (2026-11-25).
                    Log.w(TAG, "microphone is silenced in the background; falling back to the sheet")
                    abandon()
                    BubbleService.micReady = false
                    onSilentMic()
                    return@launch
                }
                delay(55)
            }
        }
        return true
    }

    /** Abandon the take without transcribing it. */
    fun abandon() {
        ampJob?.cancel()
        streaming?.cancel()
        streaming = null
        BubbleService.recordingStopper = null
        recorder?.cancel()
        recorder = null
        active = false
        BubbleService.instance?.showIdle()
    }

    private fun stop(ctx: Context, s: Settings) {
        val rec = recorder ?: return
        recorder = null
        ampJob?.cancel()
        BubbleService.recordingStopper = null
        val samples = rec.stop()
        // Pieces decoded while talking came from the isolated audio; a take that fell back on the
        // microphone is decoded whole.
        if (rec.isolationFellBack) streaming?.cancel()
        val stream = streaming.takeUnless { rec.isolationFellBack }
        streaming = null
        val durationSec = ((System.currentTimeMillis() - startMs) / 1000L).toInt().coerceAtLeast(1)
        val host = hostPkg
        if (samples == null) {
            stream?.cancel()
            val rejected = rec.gateRejection
            if (rejected == null) {
                active = false
                BubbleService.instance?.showIdle()
                return
            }
            // The speaker gate heard speech but none of it as the enrolled voice. Typing it could be
            // the TV; dropping it silently lost the user's own words. Keep it retryable from Home.
            BubbleService.instance?.showNotYourVoice()
            scope.launch {
                try {
                    val label = appLabel(ctx, host)
                    withContext(Dispatchers.IO) {
                        PendingAudio.begin(ctx, rejected.samples, durationSec, host, label, s.sttModel)
                    }?.let { PendingAudio.release(it.id) }
                } finally {
                    active = false
                }
            }
            return
        }
        BubbleService.instance?.showWorking()
        scope.launch {
            var pendingId: String? = null
            try {
                val label = appLabel(ctx, host)
                // Write-ahead, as in the sheet: a failed or killed transcription stays
                // retryable from Home instead of taking the words with it.
                pendingId = withContext(Dispatchers.IO) {
                    PendingAudio.begin(ctx, samples, durationSec, host, label, s.sttModel)?.id
                }
                val vocab = VocabRepository(ctx).get()
                val bias = if (vocab.isEmpty()) null else VocabCorrector.biasPrompt(vocab)
                // Pieces already decoded while recording; only the tail is left. If any piece
                // failed, decode the whole take as before. The ticker feeds the progress ring.
                val ticker = launch {
                    while (isActive) {
                        DictationStatus.progress.value = TranscribeProgress.fraction(SystemClock.uptimeMillis()) ?: 0f
                        delay(PROGRESS_TICK_MS)
                    }
                }
                val raw = try {
                    val streamed = stream?.finish()
                    if (stream == null || shouldFallbackWholeTake(streamed, samples.size)) {
                        if (stream != null && streamed != null) {
                            Log.w(TAG, "streaming returned empty for ${"%.1f".format(samples.size / AudioRecorder.SAMPLE_RATE.toFloat())}s audio; retrying whole take")
                        }
                        val floats = WavIo.toFloats(samples)
                        TranscribeProgress.begin(
                            OnDeviceStt.resolveModel(ctx, s.sttModel),
                            floats.size / AudioRecorder.SAMPLE_RATE.toFloat(),
                            SystemClock.uptimeMillis(),
                        )
                        OnDeviceStt.transcribe(ctx, s, floats, bias)
                    } else {
                        streamed.orEmpty()
                    }
                } finally {
                    ticker.cancel()
                    TranscribeProgress.end()
                }
                DictationStatus.progress.value = 1f
                val text = if (vocab.isEmpty()) raw else VocabCorrector.correct(raw, vocab)
                if (text.isBlank()) {
                    Log.i(TAG, "empty transcript (${s.sttModel}, ${durationSec}s, ${samples.size} samples)")
                    BubbleService.instance?.showEmptyTranscript()
                    pendingId?.let { PendingAudio.release(it) }
                    return@launch
                }
                PcLink.deliver(s, text) {
                    if (!OpenWisprAccessibilityService.enqueueInsert(text, s.autoEnterMs(), s.fieldOnScreen())) {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("rewrite", text))
                        BubbleService.instance?.showClipboardFallback()
                    }
                }
                LastDictation.set(ctx, text)
                recordHistory(ctx, host, label, durationSec, raw, text, s)
                pendingId?.let { id -> withContext(Dispatchers.IO) { runCatching { PendingAudio.settle(ctx, id, text) } } }
            } catch (e: Exception) {
                Log.e(TAG, "headless transcription failed; audio kept for retry", e)
                // Android 11+ drops background toasts; show on the bubble instead.
                BubbleService.instance?.showTranscriptionFailed()
                pendingId?.let { PendingAudio.release(it) }
            } finally {
                active = false
            }
        }
    }

    private fun recordHistory(ctx: Context, pkg: String, label: String, durationSec: Int, before: String, after: String, s: Settings) {
        val words = after.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        val entry = DictationEntry(
            id = "${System.currentTimeMillis()}-${after.hashCode() and 0xffff}",
            timestamp = System.currentTimeMillis(),
            appPackage = pkg,
            appLabel = label,
            durationSec = durationSec,
            words = words,
            accepted = true,
            onDevice = true,
            before = before,
            after = after,
        )
        Thread { runCatching { DictationHistory.record(ctx, entry) } }.start()
    }

    private fun appLabel(ctx: Context, pkg: String): String {
        if (pkg.isBlank()) return "Dictation"
        return runCatching {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }
}
