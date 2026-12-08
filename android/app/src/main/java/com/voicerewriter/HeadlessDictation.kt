package com.voicerewriter

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.voicerewriter.textproc.VocabCorrector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

    /** 기록 유지(`keepHistory`)가 꺼져 있으면 실패·거부 경로에서도 PendingAudio를 디스크에 남기지 않는다. */
    internal fun shouldPersistPending(keepHistory: Boolean): Boolean = keepHistory

    /**
     * 700ms 무음 감시 시 시트 폴백 여부: API 29+에서 타 앱 마이크 점유([isClientSilenced])로 확인되면
     * FGS 차단이 아니므로 시트 폴백(`micReady = false`) 대신 마이크 점유 안내만 띄우고 중단한다.
     */
    internal fun shouldFallbackToSheetOnSilentMic(isClientSilenced: Boolean): Boolean = !isClientSilenced

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var recorder: AudioRecorder? = null
    private var streaming: StreamingWhisper? = null
    private var ampJob: Job? = null
    private var transcribeJob: Job? = null
    private var activePendingId: String? = null
    private var activeAppContext: Context? = null
    private var hostPkg: String = ""
    private var startMs = 0L
    /** 비동기 [AudioRecorder.start] 진행 중 [cancel]이 개입했는지 판별하는 세대 카운터. */
    @Volatile private var startGeneration = 0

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
     * 헤드리스 받아쓰기를 시작한다. 메인 스레드 블로킹을 막기 위해 [AudioRecorder.start]는
     * [Dispatchers.IO]에서 실행하고, 시작에 실패하면 `false`를 반환해 호출자가 시트로 폴백하게 한다.
     */
    suspend fun start(ctx: Context, s: Settings, onSilentMic: () -> Unit): Boolean {
        if (active) return true
        val app = ctx.applicationContext
        val gen = ++startGeneration
        active = true
        activeAppContext = app
        scope.launch(Dispatchers.IO) {
            if (!DictationHistory.keepHistory(app)) {
                runCatching { PendingAudio.purgeAll(app) }
            }
        }
        val rec = AudioRecorder(app)
        // start() 내부 블루투스 연결 대기 중 cancel()이 호출돼도 즉시 정리되도록 선등록한다.
        recorder = rec
        hostPkg = OpenWisprAccessibilityService.lastHostPackage.orEmpty()
        startMs = System.currentTimeMillis()
        val started = try {
            withContext(Dispatchers.IO) {
                try {
                    rec.start(
                        vadAutoStop = s.vadAutoStop,
                        hangoverSeconds = s.autoStopSeconds,
                        quiet = s.quietMode,
                        speakerGate = s.speakerGate,
                        voiceIsolation = s.voiceIsolation,
                        onAutoStop = { stop(app, s) },
                        audioFocusMode = s.audioFocusMode,
                        preferExternalMic = s.preferExternalMic,
                        excludedExternalMics = s.excludedExternalMicSet(),
                        onSilenced = { handleMicSilenced(rec) },
                    )
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "recorder failed to start", e)
                    false
                }
            }
        } catch (e: CancellationException) {
            if (startGeneration == gen) active = false
            if (recorder === rec) recorder = null
            withContext(NonCancellable + Dispatchers.Default) { runCatching { rec.cancel() } }
            throw e
        }
        // 녹음기 초기화 도중 cancel()이 호출된 경우 시트 폴백 없이 즉시 녹음기를 정리한다.
        if (!active || startGeneration != gen) {
            if (recorder === rec) recorder = null
            withContext(NonCancellable + Dispatchers.Default) { runCatching { rec.cancel() } }
            return true
        }
        if (!started || !rec.isRecording) {
            if (recorder === rec) recorder = null
            active = false
            return false
        }
        // 10분 유휴·메모리 압박으로 내려간 모델을 발화 도중 백그라운드로 미리 올려 말 끝난 뒤 대기를 줄인다.
        OnDeviceStt.warmAsync(app, s)
        // Whisper: start decoding at each pause while the user is still talking.
        val pkgSnapshot = hostPkg.ifBlank { null }
        streaming = if (s.pipelinedWhisper) {
            var cached: String? = null
            var loaded = false
            StreamingWhisper(app, s, rec, scope) {
                if (!loaded) {
                    cached = VocabRepository(app).biasPromptForPackage(pkgSnapshot).ifBlank { null }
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
                    if (!shouldFallbackToSheetOnSilentMic(rec.isClientSilenced)) {
                        // 타 앱이 마이크를 점유해 무음화된 경우 FGS 차단이 아니므로 micReady를 내리지 않는다.
                        Log.w(TAG, "microphone silenced by another app during startup probe; stopping")
                        abandonForSilenced()
                        BubbleService.instance?.showMicSilenced()
                        return@launch
                    }
                    // A live microphone is never digital zero for this long; a silenced one is.
                    // Timed from when it opened: model loading in start() once used up the 0.7s
                    // and sent every take to the sheet, with no progress ring (2026-11-25).
                    Log.w(TAG, "microphone is silenced in the background; falling back to the sheet")
                    abandonForFallback()
                    BubbleService.micReady = false
                    onSilentMic()
                    return@launch
                }
                delay(55)
            }
        }
        return true
    }

    /** 녹음 중 타 앱 마이크 점유(isClientSilenced)가 감지되면 즉시 녹음을 중단하고 버블에 알린다. */
    private fun handleMicSilenced(target: AudioRecorder) {
        if (recorder !== target || !active) return
        Log.w(TAG, "microphone silenced by another app mid-recording; stopping")
        ampJob?.cancel()
        ampJob = null
        streaming?.cancel()
        streaming = null
        BubbleService.recordingStopper = null
        recorder = null
        active = false
        DictationStatus.silence.value = 0f
        BubbleService.instance?.showMicSilenced()
        scope.launch(Dispatchers.Default) { target.cancel() }
    }

    /**
     * 진행 중인 녹음 또는 전사 작업을 즉시 취소한다.
     * 실행 중인 코루틴·스트리밍·녹음기를 정리하고 미저장 PendingAudio를 폐기한 뒤 버블을 대기 상태로 돌린다.
     */
    fun cancel() {
        startGeneration++
        ampJob?.cancel()
        ampJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        streaming?.cancel()
        streaming = null
        BubbleService.recordingStopper = null
        val rec = recorder
        recorder = null
        val pendingId = activePendingId
        activePendingId = null
        val appCtx = activeAppContext
        active = false
        DictationStatus.silence.value = 0f
        DictationStatus.progress.value = 0f
        BubbleService.instance?.showIdle()
        if (rec != null) {
            scope.launch(Dispatchers.Default) { rec.cancel() }
        }
        if (pendingId != null && appCtx != null) {
            scope.launch(Dispatchers.IO) { runCatching { PendingAudio.discard(appCtx, pendingId) } }
        }
    }

    /** Abandon the take without transcribing it. */
    fun abandon() {
        cancel()
    }

    /** 타 앱 마이크 점유 감지 시 버블 idle 덮어쓰기 없이 녹음기만 닫는다. */
    private suspend fun abandonForSilenced() {
        streaming?.cancel()
        streaming = null
        BubbleService.recordingStopper = null
        val rec = recorder
        recorder = null
        active = false
        DictationStatus.silence.value = 0f
        if (rec != null) {
            withContext(Dispatchers.Default) { rec.cancel() }
        }
    }

    /** 무음 마이크 폴백 시 시트가 마이크를 다시 열기 전에 백그라운드에서 녹음기를 완전히 닫는다. */
    private suspend fun abandonForFallback() {
        streaming?.cancel()
        streaming = null
        BubbleService.recordingStopper = null
        val rec = recorder
        recorder = null
        active = false
        BubbleService.instance?.showIdle()
        if (rec != null) {
            withContext(Dispatchers.Default) { rec.cancel() }
        }
    }

    private suspend fun releaseOrDiscardPending(ctx: Context, id: String?) {
        if (id == null) return
        if (DictationHistory.keepHistory(ctx)) {
            PendingAudio.release(id)
        } else {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { PendingAudio.discard(ctx, id) }
            }
        }
    }

    private fun stop(ctx: Context, s: Settings) {
        val rec = recorder ?: return
        recorder = null
        ampJob?.cancel()
        ampJob = null
        BubbleService.recordingStopper = null
        val streamRef = streaming
        streaming = null
        val durationSec = ((System.currentTimeMillis() - startMs) / 1000L).toInt().coerceAtLeast(1)
        val host = hostPkg
        BubbleService.instance?.showWorking()
        var currentJob: Job? = null
        currentJob = scope.launch(start = CoroutineStart.LAZY) {
            var pendingId: String? = null
            try {
                // rec.stop()은 vox.flush() + SpeakerGate.finishAndApply()를 포함하므로 백그라운드에서 수행한다.
                val samples = withContext(Dispatchers.Default) { rec.stop() }
                // Pieces decoded while talking came from the isolated audio; a take that fell back on the
                // microphone is decoded whole.
                if (rec.isolationFellBack) streamRef?.cancel()
                val stream = streamRef.takeUnless { rec.isolationFellBack }
                val keepHistory = withContext(Dispatchers.IO) { DictationHistory.keepHistory(ctx) }

                if (samples == null) {
                    stream?.cancel()
                    val rejected = rec.gateRejection
                    if (rejected == null) {
                        BubbleService.instance?.showIdle()
                        return@launch
                    }
                    // The speaker gate heard speech but none of it as the enrolled voice. Typing it could be
                    // the TV; dropping it silently lost the user's own words. Keep it retryable from Home
                    // only when history persistence is enabled.
                    BubbleService.instance?.showNotYourVoice()
                    if (shouldPersistPending(keepHistory)) {
                        val label = appLabel(ctx, host)
                        withContext(Dispatchers.IO) {
                            PendingAudio.begin(
                                ctx, rejected.samples, durationSec, host, label, s.sttModel,
                                reason = "gate_rejected",
                                quietMode = s.quietMode,
                                voiceIsolation = s.voiceIsolation,
                            )
                        }?.let { PendingAudio.release(it.id) }
                    }
                    return@launch
                }

                val label = appLabel(ctx, host)
                // Write-ahead, as in the sheet: a failed or killed transcription stays
                // retryable from Home instead of taking the words with it (only when keepHistory is on).
                pendingId = if (shouldPersistPending(keepHistory)) {
                    withContext(Dispatchers.IO) {
                        PendingAudio.begin(
                            ctx, samples, durationSec, host, label, s.sttModel,
                            reason = "",
                            quietMode = s.quietMode,
                            voiceIsolation = s.voiceIsolation,
                        )?.id
                    }
                } else null
                activePendingId = pendingId
                if (!isActive) throw CancellationException()

                val vocabRepo = VocabRepository(ctx)
                val vocab = vocabRepo.get()
                val bias = if (vocab.isEmpty()) null else VocabCorrector.biasPrompt(
                    vocab,
                    packageName = host.ifBlank { null },
                ).ifBlank { null }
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
                    val id = pendingId
                    pendingId = null
                    if (activePendingId == id) activePendingId = null
                    if (id != null && keepHistory) {
                        withContext(Dispatchers.IO) { runCatching { PendingAudio.updateReason(ctx, id, "empty") } }
                    }
                    releaseOrDiscardPending(ctx, id)
                    return@launch
                }
                PcLink.deliver(s, text, enter = s.pcEnter) {
                    if (!OpenWisprAccessibilityService.enqueueInsert(text, s.autoEnterMs(), s.fieldOnScreen())) {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("rewrite", text))
                        BubbleService.instance?.showClipboardFallback()
                    }
                }
                LastDictation.set(ctx, text)
                recordHistory(ctx, host, label, durationSec, raw, text, s)
                pendingId?.let { id ->
                    pendingId = null
                    if (activePendingId == id) activePendingId = null
                    withContext(Dispatchers.IO) { runCatching { PendingAudio.settle(ctx, id, text) } }
                }
            } catch (e: CancellationException) {
                streamRef?.cancel()
                val id = pendingId
                pendingId = null
                if (activePendingId == id) activePendingId = null
                if (id != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { PendingAudio.discard(ctx, id) }
                    }
                }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "headless transcription failed; audio kept for retry", e)
                // Android 11+ drops background toasts; show on the bubble instead.
                BubbleService.instance?.showTranscriptionFailed()
                val id = pendingId
                pendingId = null
                if (activePendingId == id) activePendingId = null
                if (id != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        if (DictationHistory.keepHistory(ctx)) {
                            runCatching { PendingAudio.updateReason(ctx, id, "error") }
                        }
                    }
                }
                releaseOrDiscardPending(ctx, id)
            } finally {
                val id = pendingId
                if (id != null) {
                    if (activePendingId == id) activePendingId = null
                    releaseOrDiscardPending(ctx, id)
                }
                if (transcribeJob === currentJob) {
                    transcribeJob = null
                    active = false
                }
            }
        }
        transcribeJob = currentJob
        currentJob.start()
    }

    private fun recordHistory(ctx: Context, pkg: String, label: String, durationSec: Int, before: String, after: String, s: Settings) {
        val words = after.trim().split(WHITESPACE_REGEX).count { it.isNotBlank() }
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
        scope.launch(Dispatchers.IO) { runCatching { DictationHistory.record(ctx, entry) } }
    }

    private fun appLabel(ctx: Context, pkg: String): String {
        if (pkg.isBlank()) return "Dictation"
        return runCatching {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }
}
